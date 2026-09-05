package com.jobsearcher.service;

import com.jobsearcher.manager.CandidateSkillManager;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.model.Skill;
import com.jobsearcher.repository.SkillRepository;
import com.jobsearcher.service.llm.LLMAbstractEngine;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Free, local-only alternative to {@link CvMatchService}'s LLM-based scoring: matches the candidate's
 * own skill list ({@link CandidateSkillManager}, the {@code /profile} Skills tab table — the same
 * source {@link SkillGapService} already reads) against a vacancy's structured {@link Skill} tags via
 * embedding cosine similarity — no LLM
 * generation call, just {@link SkillEmbeddingService}'s cached skill-name embeddings and a threshold.
 * Meant for a quick, zero-cost "% match" signal; {@link CvMatchService}'s fuller matches/differences
 * narrative stays available separately for whichever vacancies are worth the LLM spend. Still uses
 * {@link RateLimiterService#getEngine()}'s {@code embed()} (Gemini or Ollama, whichever is the active
 * provider on {@code /llm-config}) — pick Ollama there to keep this path fully free.
 */
@Service
public class VectorMatchService {

    /** Cosine-distance ceiling (0 = identical, 2 = opposite) for a vacancy skill to count as "covered" by some candidate skill. Looser than {@link CvMatchService#CACHE_MAX_DISTANCE_KEY} on purpose — that one guards against reusing a wrong LLM answer for a near-duplicate vacancy; this one matches different (but synonymous) skill names against each other, e.g. "JS" vs "JavaScript", so it needs more slack. */
    public static final String THRESHOLD_KEY = "cv_match_vector_threshold";
    // nomic-embed-text (the default free Ollama embedding model) puts genuinely related short skill
    // phrases (e.g. "kafka streams" vs "apache kafka") at cosine distance ~0.33-0.50 and unrelated
    // pairs at ~0.59+ — a much looser cluster than embeddings of full sentences/paragraphs. 0.25 was
    // calibrated for the latter and matched almost nothing in practice; 0.5 sits just past the
    // related-pairs cluster.
    public static final double DEFAULT_THRESHOLD = 0.5;

    /** Bump whenever the alias list format or {@link #match} logic changes meaningfully — {@code VectorMatchRescoreScheduler} rescores any stored job whose {@code cv_match_vector_algo_version} is behind this. */
    public static final int ALGO_VERSION = 1;

    /** Synonym groups checked before the embedding fallback, so known abbreviations ("JS"/"JavaScript") aren't left entirely to embedding-distance luck across providers. One group per line, comma-separated. */
    public static final String ALIASES_KEY = "cv_match_vector_aliases";
    public static final String DEFAULT_ALIASES = String.join("\n",
            "js,javascript",
            "ts,typescript",
            "k8s,kubernetes,kube",
            "ml,machine learning",
            "ai,artificial intelligence",
            "ci/cd,cicd,continuous integration,continuous delivery,continuous deployment",
            "aws,amazon web services",
            "gcp,google cloud platform,google cloud",
            "postgres,postgresql",
            "mongo,mongodb",
            "k6,grafana k6",
            "oop,object oriented programming,object-oriented programming",
            "rest,restful,rest api,restful api",
            "ui,user interface",
            "ux,user experience",
            "db,database",
            "nlp,natural language processing",
            "sql server,mssql,microsoft sql server",
            "vcs,version control,version control system",
            "oauth,oauth2,oauth 2.0");

    private final JobPostingManager jobPostingManager;
    private final JsPropertyManager jsPropertyManager;
    private final RateLimiterService rateLimiterService;
    private final SkillEmbeddingService skillEmbeddingService;
    private final SkillRepository skillRepository;
    private final CandidateSkillManager candidateSkillManager;
    private final VacancyDescriptionRefresher descriptionRefresher;

    public VectorMatchService(JobPostingManager jobPostingManager,
                               JsPropertyManager jsPropertyManager,
                               RateLimiterService rateLimiterService,
                               SkillEmbeddingService skillEmbeddingService,
                               SkillRepository skillRepository,
                               CandidateSkillManager candidateSkillManager,
                               VacancyDescriptionRefresher descriptionRefresher) {
        this.jobPostingManager = jobPostingManager;
        this.jsPropertyManager = jsPropertyManager;
        this.rateLimiterService = rateLimiterService;
        this.skillEmbeddingService = skillEmbeddingService;
        this.skillRepository = skillRepository;
        this.candidateSkillManager = candidateSkillManager;
        this.descriptionRefresher = descriptionRefresher;
    }

    public record VectorMatchResult(int score, List<String> matchedSkills, List<String> missingSkills) {}

    /** Why {@link #scoreJob}/{@link #scoreManual} declined to compute — surfaced to the UI instead of a silent empty result. */
    public static class NotComputable extends RuntimeException {
        public NotComputable(String message) { super(message); }
    }

    public double getThreshold() {
        return jsPropertyManager.findById(THRESHOLD_KEY).map(JsProperty::getValue)
                .map(v -> {
                    try {
                        return Double.parseDouble(v.trim());
                    } catch (NumberFormatException e) {
                        return DEFAULT_THRESHOLD;
                    }
                })
                .orElse(DEFAULT_THRESHOLD);
    }

    /** Raw {@link #ALIASES_KEY} text (one comma-separated synonym group per line) — editable on {@code /prompts}' "CV Match (vector-only)" tab. */
    public String getAliasesRaw() {
        return jsPropertyManager.findById(ALIASES_KEY).map(JsProperty::getValue).orElse(DEFAULT_ALIASES);
    }

    /** Normalized alias term -> group index, parsed from {@link #getAliasesRaw()}. */
    private Map<String, Integer> getAliasGroups() {
        String raw = getAliasesRaw();
        Map<String, Integer> groupByTerm = new HashMap<>();
        String[] lines = raw.split("\\r?\\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) continue;
            for (String term : line.split(",")) {
                String normalized = SkillEmbeddingService.normalize(term);
                if (!normalized.isEmpty()) groupByTerm.put(normalized, i);
            }
        }
        return groupByTerm;
    }

    /**
     * Computes and persists (the {@code cv_match_vector_*} columns, parallel to {@code cv_match_score}
     * et al.) the vector-only match for one stored job — vacancy skills come from its
     * {@link JobPosting#getSkillEntities()} tags. {@link VacancyDescriptionRefresher#ensureDescription}
     * (the same lazy single-job-page/origin-site backfill {@link CvMatchService} and friends rely on) is
     * only invoked when the job has no skill tags yet — it unconditionally re-fetches the posting page
     * over the network (most scrapers override {@code fetchSingleJob}), so skipping it whenever
     * {@link JobPosting#getSkillEntities()} is already non-empty avoids a needless live HTTP call on
     * every score, not just the first. Synchronous: no LLM generation call is involved, only cheap
     * cached embeddings, so this doesn't need the queue {@link CvMatchService#enqueue} rides.
     * <p>On {@link NotComputable} the attempt is still stamped ({@code cv_match_vector_computed_at} set,
     * score left {@code null}) so a caller sweeping unscored jobs (e.g. a background backfill) doesn't
     * retry the same uncomputable job on every pass — see {@code JobPostingRepository
     * #findUnscoredForVectorMatch}.
     */
    public VectorMatchResult scoreJob(String jobId) {
        JobPosting job = jobPostingManager.findByJobId(jobId).orElseThrow(() -> new NotComputable("Vacancy not found"));
        if (job.getSkillEntities().isEmpty()) {
            job = descriptionRefresher.ensureDescription(job);
        }
        try {
            VectorMatchResult result = matchJobSkills(job);
            job.setCvMatchVectorScore(result.score());
            job.setCvMatchVectorMissingSkills(result.missingSkills());
            job.setCvMatchVectorComputedAt(LocalDateTime.now());
            job.setCvMatchVectorAlgoVersion(ALGO_VERSION);
            jobPostingManager.save(job);
            return result;
        } catch (NotComputable e) {
            job.setCvMatchVectorComputedAt(LocalDateTime.now());
            jobPostingManager.save(job);
            throw e;
        }
    }

    public void clear(String jobId) {
        jobPostingManager.findByJobId(jobId).ifPresent(job -> {
            job.setCvMatchVectorScore(null);
            job.setCvMatchVectorMissingSkills(null);
            job.setCvMatchVectorComputedAt(null);
            job.setCvMatchVectorAlgoVersion(null);
            jobPostingManager.save(job);
        });
    }

    /**
     * Manual analogue for a pasted vacancy description — there's no scraped {@link Skill} list for
     * free text, so the "vacancy skills" side is approximated as whichever names from the existing
     * {@code skills} vocabulary (the same tags real postings carry) literally appear in the pasted
     * text. Deliberately reuses the exact same {@link #match} core (and the same threshold setting) as
     * {@link #scoreJob} rather than a separate heuristic, so tuning one tunes both.
     */
    public VectorMatchResult scoreManual(String description) {
        return matchManualSkills(description);
    }

    /**
     * Non-persisting analogue of {@link #scoreJob}: the candidate's vector-matched skill names for a
     * job's structured skill tags, in the vacancy's own exact wording, without writing the
     * {@code /vacancies} vector-match badge onto the job row. Used by {@code CvGenerationService}'s
     * optimized patch step to pre-fill guaranteed-exact-keyword {@code skills_additions} ahead of the
     * LLM call — see {@code ARCHITECTURE_WEBAPP.md} rule 5h.
     */
    public VectorMatchResult matchJobSkills(JobPosting job) {
        List<String> vacancySkills = job.getSkillEntities().stream()
                .filter(s -> !s.isNotSkill())
                .map(Skill::getName)
                .toList();
        if (vacancySkills.isEmpty()) {
            throw new NotComputable("This vacancy has no structured skill tags to match against");
        }
        return matchAgainstCandidate(vacancySkills);
    }

    /** Manual-paste analogue of {@link #matchJobSkills} — {@link #scoreManual} is just a thin alias for this. */
    public VectorMatchResult matchManualSkills(String description) {
        if (description == null || description.isBlank()) {
            throw new NotComputable("Vacancy description text is required");
        }
        List<String> vacancySkills = extractKnownSkillsFromText(description);
        if (vacancySkills.isEmpty()) {
            throw new NotComputable("No known skills recognized in the pasted text");
        }
        return matchAgainstCandidate(vacancySkills);
    }

    /** Shared candidate-skills/engine setup + matching core for {@link #scoreJob}, {@link #scoreManual}, {@link #matchJobSkills} and {@link #matchManualSkills}. */
    private VectorMatchResult matchAgainstCandidate(List<String> vacancySkills) {
        List<String> candidateSkills = candidateSkills();
        if (candidateSkills.isEmpty()) {
            throw new NotComputable("No candidate skills set on /profile");
        }
        LLMAbstractEngine engine = rateLimiterService.getEngine();
        if (!engine.isConfigured()) {
            throw new NotComputable(engine.getProviderId() + " is not configured on /llm-config");
        }
        return match(engine, candidateSkills, vacancySkills);
    }

    private VectorMatchResult match(LLMAbstractEngine engine, List<String> candidateSkills, List<String> vacancySkills) {
        double threshold = getThreshold();
        Map<String, Integer> aliasGroups = getAliasGroups();
        Set<Integer> candidateAliasGroups = candidateSkills.stream()
                .map(SkillEmbeddingService::normalize)
                .map(aliasGroups::get)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());

        Set<String> allTexts = new LinkedHashSet<>(candidateSkills);
        allTexts.addAll(vacancySkills);
        Map<String, float[]> embeddings = skillEmbeddingService.embedAll(engine, allTexts);

        List<float[]> candidateEmbeddings = candidateSkills.stream()
                .map(SkillEmbeddingService::normalize)
                .map(embeddings::get)
                .filter(Objects::nonNull)
                .toList();

        List<String> matched = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (String vacancySkill : new LinkedHashSet<>(vacancySkills)) {
            Integer vacancyAliasGroup = aliasGroups.get(SkillEmbeddingService.normalize(vacancySkill));
            if (vacancyAliasGroup != null && candidateAliasGroups.contains(vacancyAliasGroup)) {
                matched.add(vacancySkill);
                continue;
            }

            float[] target = embeddings.get(SkillEmbeddingService.normalize(vacancySkill));
            if (target == null || candidateEmbeddings.isEmpty()) {
                missing.add(vacancySkill);
                continue;
            }
            double best = candidateEmbeddings.stream().mapToDouble(c -> cosineDistance(target, c)).min().orElse(2.0);
            if (best <= threshold) matched.add(vacancySkill); else missing.add(vacancySkill);
        }

        int total = matched.size() + missing.size();
        int score = total == 0 ? 0 : Math.round(100f * matched.size() / total);
        return new VectorMatchResult(score, matched, missing);
    }

    private List<String> candidateSkills() {
        return candidateSkillManager.findAllSkillNames();
    }

    /** Every {@code skills} vocabulary name that appears (case-insensitive, word-boundary) in {@code text} — see {@link #scoreManual}. */
    private List<String> extractKnownSkillsFromText(String text) {
        List<String> found = new ArrayList<>();
        for (Skill skill : skillRepository.findAll()) {
            if (skill.isNotSkill()) continue;
            String name = skill.getName();
            if (name == null || name.isBlank()) continue;
            Pattern pattern = Pattern.compile("(?<!\\w)" + Pattern.quote(name) + "(?!\\w)", Pattern.CASE_INSENSITIVE);
            if (pattern.matcher(text).find()) found.add(name);
        }
        return found;
    }

    private static double cosineDistance(float[] a, float[] b) {
        double dot = 0, normA = 0, normB = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        if (normA == 0 || normB == 0) return 2.0;
        return 1 - (dot / (Math.sqrt(normA) * Math.sqrt(normB)));
    }
}

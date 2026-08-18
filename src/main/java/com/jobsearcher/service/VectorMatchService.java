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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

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

    private final JobPostingManager jobPostingManager;
    private final JsPropertyManager jsPropertyManager;
    private final RateLimiterService rateLimiterService;
    private final SkillEmbeddingService skillEmbeddingService;
    private final SkillRepository skillRepository;
    private final CandidateSkillManager candidateSkillManager;

    public VectorMatchService(JobPostingManager jobPostingManager,
                               JsPropertyManager jsPropertyManager,
                               RateLimiterService rateLimiterService,
                               SkillEmbeddingService skillEmbeddingService,
                               SkillRepository skillRepository,
                               CandidateSkillManager candidateSkillManager) {
        this.jobPostingManager = jobPostingManager;
        this.jsPropertyManager = jsPropertyManager;
        this.rateLimiterService = rateLimiterService;
        this.skillEmbeddingService = skillEmbeddingService;
        this.skillRepository = skillRepository;
        this.candidateSkillManager = candidateSkillManager;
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

    /**
     * Computes and persists (the {@code cv_match_vector_*} columns, parallel to {@code cv_match_score}
     * et al.) the vector-only match for one stored job — vacancy skills come from its already-scraped
     * {@link JobPosting#getSkillEntities()} tags, never re-extracted. Synchronous: no LLM generation
     * call is involved, only cheap cached embeddings, so this doesn't need the queue {@link
     * CvMatchService#enqueue} rides.
     */
    public VectorMatchResult scoreJob(String jobId) {
        JobPosting job = jobPostingManager.findByJobId(jobId).orElseThrow(() -> new NotComputable("Vacancy not found"));
        List<String> vacancySkills = job.getSkillEntities().stream()
                .filter(s -> !s.isNotSkill())
                .map(Skill::getName)
                .toList();
        if (vacancySkills.isEmpty()) {
            throw new NotComputable("This vacancy has no structured skill tags to match against");
        }
        List<String> candidateSkills = candidateSkills();
        if (candidateSkills.isEmpty()) {
            throw new NotComputable("No candidate skills set on /profile");
        }
        LLMAbstractEngine engine = rateLimiterService.getEngine();
        if (!engine.isConfigured()) {
            throw new NotComputable(engine.getProviderId() + " is not configured on /llm-config");
        }

        VectorMatchResult result = match(engine, candidateSkills, vacancySkills);

        job.setCvMatchVectorScore(result.score());
        job.setCvMatchVectorMissingSkills(result.missingSkills());
        job.setCvMatchVectorComputedAt(LocalDateTime.now());
        jobPostingManager.save(job);
        return result;
    }

    public void clear(String jobId) {
        jobPostingManager.findByJobId(jobId).ifPresent(job -> {
            job.setCvMatchVectorScore(null);
            job.setCvMatchVectorMissingSkills(null);
            job.setCvMatchVectorComputedAt(null);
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
        if (description == null || description.isBlank()) {
            throw new NotComputable("Vacancy description text is required");
        }
        List<String> candidateSkills = candidateSkills();
        if (candidateSkills.isEmpty()) {
            throw new NotComputable("No candidate skills set on /profile");
        }
        List<String> vacancySkills = extractKnownSkillsFromText(description);
        if (vacancySkills.isEmpty()) {
            throw new NotComputable("No known skills recognized in the pasted text");
        }
        LLMAbstractEngine engine = rateLimiterService.getEngine();
        if (!engine.isConfigured()) {
            throw new NotComputable(engine.getProviderId() + " is not configured on /llm-config");
        }
        return match(engine, candidateSkills, vacancySkills);
    }

    private VectorMatchResult match(LLMAbstractEngine engine, List<String> candidateSkills, List<String> vacancySkills) {
        double threshold = getThreshold();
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

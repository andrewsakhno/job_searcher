package com.jobsearcher.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.config.DefaultValuesConfig;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.scraper.JobScraper;
import com.jobsearcher.service.llm.LLMAbstractEngine;
import com.jobsearcher.service.llm.LlmProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Computes a CV-match score for a vacancy against the candidate's "Key Points from CV" text, via
 * whichever LLM provider is currently active ({@link RateLimiterService#getEngine()} — Gemini or a
 * locally-running Ollama instance, see {@code com.jobsearcher.service.llm}). Requests ride
 * {@link RateLimiterService#enqueuePersisted} with {@link RateLimiterService.RequestType#CV_MATCH}
 * (payload: jobId), keyed by jobId so a job can only be queued once ({@link #isQueued}) — same
 * shared {@code llm_processing_queue} table and worker lane as translate/verify-key/CV-generate
 * (see {@link RateLimiterService}). The actual call is made through
 * {@link com.jobsearcher.service.llm.LLMAbstractEngine#submit}, which serializes it on that
 * engine's own lane and, on a retryable failure, steps down through its configured models
 * heaviest-to-lightest rather than failing the job outright — see that class's Javadoc for the
 * cascade/exhaustion semantics.
 */
@Service
public class CvMatchService {

    private static final Logger log = LoggerFactory.getLogger(CvMatchService.class);

    public static final String CV_KEY_POINTS_KEY = "cv_key_points";
    public static final String PROMPT_KEY = "cv_match_prompt";
    public static final String THRESHOLD_GREEN_KEY = "cv_match_threshold_green";
    public static final String THRESHOLD_YELLOW_LOW_KEY = "cv_match_threshold_yellow_low";
    public static final String THRESHOLD_YELLOW_HIGH_KEY = "cv_match_threshold_yellow_high";
    public static final String VACANCY_SCORE_MODEL_KEY = "vacancy_score_model";
    /** Prompt + model-override keys for the manual "Check skills" flow ({@code cv-generate-manual.js}) — kept independent of {@link #PROMPT_KEY}/{@link #VACANCY_SCORE_MODEL_KEY} so tuning the per-vacancy score prompt/model can't silently change the pasted-text flow, and vice versa. */
    public static final String MANUAL_PROMPT_KEY = "cv_match_manual_prompt";
    public static final String MANUAL_MODEL_KEY = "cv_match_manual_model";

    public static final int DEFAULT_THRESHOLD_GREEN = 80;
    public static final int DEFAULT_THRESHOLD_YELLOW_LOW = 40;
    public static final int DEFAULT_THRESHOLD_YELLOW_HIGH = 60;

    private static final Pattern CODE_FENCE = Pattern.compile("```(?:json)?\\s*([\\s\\S]*?)\\s*```");

    private final JobPostingManager jobPostingManager;
    private final JsPropertyManager jsPropertyManager;
    private final RateLimiterService rateLimiterService;
    private final DefaultValuesConfig defaultValuesConfig;
    private final List<JobScraper> scrapers;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * Last failure/skip reason per jobId, so the `/vacancies` score button can show *why* a job
     * left the queue without a score instead of silently reverting to "not scored yet" (which used
     * to look identical to "never attempted" and led users to repeatedly re-click a request that
     * kept failing the same way — e.g. Gemini returning a transient 503). In-memory only, not
     * persisted (same tradeoff as {@link RateLimiterService}'s result cache): losing it on restart
     * just means the button goes back to its default unscored look, no worse than before this
     * existed. Cleared on a successful score ({@link #computeAndSave}) or an explicit
     * {@link #clear(String)}.
     */
    private final Map<String, String> lastErrors = new ConcurrentHashMap<>();

    public CvMatchService(JobPostingManager jobPostingManager,
                           JsPropertyManager jsPropertyManager,
                           RateLimiterService rateLimiterService,
                           DefaultValuesConfig defaultValuesConfig,
                           List<JobScraper> scrapers) {
        this.jobPostingManager = jobPostingManager;
        this.jsPropertyManager = jsPropertyManager;
        this.rateLimiterService = rateLimiterService;
        this.defaultValuesConfig = defaultValuesConfig;
        this.scrapers = scrapers;
        rateLimiterService.registerHandler(RateLimiterService.RequestType.CV_MATCH, this::runMatchHandler);
        rateLimiterService.registerHandler(RateLimiterService.RequestType.CV_MATCH_MANUAL, this::computeManual);
    }

    public record Thresholds(int green, int yellowLow, int yellowHigh) {}

    public Thresholds getThresholds() {
        return new Thresholds(
            intProperty(THRESHOLD_GREEN_KEY, DEFAULT_THRESHOLD_GREEN),
            intProperty(THRESHOLD_YELLOW_LOW_KEY, DEFAULT_THRESHOLD_YELLOW_LOW),
            intProperty(THRESHOLD_YELLOW_HIGH_KEY, DEFAULT_THRESHOLD_YELLOW_HIGH)
        );
    }

    private int intProperty(String key, int defaultValue) {
        return jsPropertyManager.findById(key).map(JsProperty::getValue)
            .map(v -> {
                try {
                    return Integer.parseInt(v.trim());
                } catch (NumberFormatException e) {
                    return defaultValue;
                }
            })
            .orElse(defaultValue);
    }

    /**
     * No-ops while {@link RateLimiterService#isQuotaExhausted()} — every configured model is known
     * to be out of quota until the recorded cooldown passes, so a new row would just sit there
     * (the worker leaves queued rows untouched during this window too) or, once picked up, fail the
     * same cascade again. The `/vacancies` page's red banner is the user-facing signal for this
     * state; this is the enforcement side of it. Also no-ops if this job is already queued — a job
     * can only be queued once.
     */
    public void enqueue(String jobId) {
        if (rateLimiterService.isQuotaExhausted()) {
            log.info("CV-match enqueue skipped for jobId={}: Gemini quota exhausted until {}",
                    jobId, Instant.ofEpochMilli(rateLimiterService.getQuotaExhaustedUntilMillis()));
            return;
        }
        if (rateLimiterService.isJobQueued(jobId, RateLimiterService.RequestType.CV_MATCH)) return;
        String[] override = RateLimiterService.splitModelOverride(
                jsPropertyManager.findById(VACANCY_SCORE_MODEL_KEY).map(JsProperty::getValue).orElse(""));
        Map<String, String> payload = new HashMap<>();
        payload.put("jobId", jobId);
        if (!override[0].isEmpty()) {
            payload.put("llmProvider", override[0]);
            payload.put("llmModel", override[1]);
        }
        rateLimiterService.enqueuePersisted(RateLimiterService.RequestType.CV_MATCH, jobId, payload);
    }

    public boolean isQueued(String jobId) {
        return rateLimiterService.isJobQueued(jobId, RateLimiterService.RequestType.CV_MATCH);
    }

    /**
     * Manual analogue of {@link #enqueue(String)} — scores a pasted vacancy description instead of
     * a stored {@link JobPosting}, for the "Check skills" button on the manual CV-generate modal
     * (`/vacancies`, "Generate CV from pasted vacancy text"). Rides its own
     * {@link RateLimiterService.RequestType#CV_MATCH_MANUAL} lane with its own prompt/model-override
     * keys ({@link #MANUAL_PROMPT_KEY}/{@link #MANUAL_MODEL_KEY}) — deliberately independent of
     * {@link #PROMPT_KEY}/{@link #VACANCY_SCORE_MODEL_KEY} so tuning one flow can't silently change
     * the other. Not tied to any jobId or dedup: the poll result carries
     * {@code score}/{@code matches}/{@code differences}/{@code requiredSkills} directly (see
     * {@link #computeManual}) rather than being looked up afterward, since nothing is persisted.
     * Skips the {@link RateLimiterService#isQuotaExhausted()} no-op guard {@link #enqueue} has — the
     * caller (button click) already checks {@code isConfigured()} before calling this, and a manual
     * one-off request need not respect the same "leave already-queued rows alone" dedup concern that
     * guard exists for.
     */
    public String enqueueManual(String description) {
        String[] override = RateLimiterService.splitModelOverride(
                jsPropertyManager.findById(MANUAL_MODEL_KEY).map(JsProperty::getValue).orElse(""));
        Map<String, String> payload = new HashMap<>();
        payload.put("description", description);
        if (!override[0].isEmpty()) {
            payload.put("llmProvider", override[0]);
            payload.put("llmModel", override[1]);
        }
        return rateLimiterService.enqueuePersisted(RateLimiterService.RequestType.CV_MATCH_MANUAL, payload);
    }

    /**
     * One queued CV-match request, with its 0-indexed FIFO position (how many requests of any kind
     * are ahead of it in the shared queue) and a rough ETA based on that position.
     */
    public record QueueItem(String jobId, int position, long etaSeconds) {}

    /**
     * Every currently-queued CV-match request, oldest (next to run) first, each annotated with its
     * position in the shared {@code llm_processing_queue} (across every request type, since they
     * all share one lane) and an approximate "seconds until invoked".
     */
    public List<QueueItem> queueSnapshot() {
        List<QueueItem> result = new ArrayList<>();
        for (RateLimiterService.QueueItem item : rateLimiterService.queueSnapshot()) {
            if (item.type() != RateLimiterService.RequestType.CV_MATCH) continue;
            result.add(new QueueItem(item.jobId(), item.position(), item.etaSeconds()));
        }
        return result;
    }

    /** The reason the last computation attempt for this jobId failed or was skipped, or {@code null} if there wasn't one (or it since succeeded). */
    public String getLastError(String jobId) {
        return lastErrors.get(jobId);
    }

    public void clear(String jobId) {
        rateLimiterService.removeQueued(jobId);
        lastErrors.remove(jobId);
        jobPostingManager.findByJobId(jobId).ifPresent(job -> {
            job.setCvMatchScore(null);
            job.setCvMatchMatchesRaw(null);
            job.setCvMatchDifferencesRaw(null);
            job.setCvMatchRequiredSkillsRaw(null);
            job.setCvMatchComputedAt(null);
            jobPostingManager.save(job);
        });
    }

    /** Pauses/resumes the shared LLM processing queue (every request type, not just CV-match — see {@link RateLimiterService}). */
    public void setPaused(boolean value) {
        rateLimiterService.setPaused(value);
    }

    public boolean isPaused() {
        return rateLimiterService.isPaused();
    }

    /** Stops any further draining and wipes every pending row of every request type (does not affect a computation already in flight). */
    public void clearQueue() {
        rateLimiterService.clearQueue();
    }

    private Map<String, Object> runMatchHandler(Map<String, String> payload) throws Exception {
        String jobId = payload.get("jobId");
        try {
            if (computeAndSave(payload)) {
                lastErrors.remove(jobId);
            }
            return Map.of("jobId", jobId);
        } catch (Exception e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            String message = RateLimiterService.responseBodyOrMessage(cause);
            log.warn("CV-match computation failed for jobId={}: {}", jobId, message);
            lastErrors.put(jobId, message);
            throw e;
        }
    }

    /**
     * Manual analogue of {@link #computeAndSave}: scores a pasted description against the CV key
     * points, same prompt shape (minus a vacancy title — there is no {@link JobPosting}), and returns
     * the parsed {@code score}/{@code matches}/{@code differences}/{@code requiredSkills} straight in
     * the result map instead of persisting them onto a job row.
     */
    private Map<String, Object> computeManual(Map<String, String> payload) throws Exception {
        String description = payload.get("description");
        if (description == null || description.isBlank()) {
            throw new IllegalStateException("Vacancy description text is required");
        }

        String cvKeyPoints = jsPropertyManager.findById(CV_KEY_POINTS_KEY).map(JsProperty::getValue).orElse("");
        String promptTemplate = jsPropertyManager.findById(MANUAL_PROMPT_KEY).map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(defaultValuesConfig.getCvMatchManualPrompt());
        LLMAbstractEngine engine = payload.containsKey("llmProvider")
                ? rateLimiterService.getEngine(LlmProvider.valueOf(payload.get("llmProvider")))
                : rateLimiterService.getEngine();
        String preferredModel = payload.getOrDefault("llmModel", "");

        if (!engine.isConfigured()) {
            throw new IllegalStateException(engine.getProviderId() + " is not configured on /llm-config");
        }

        String fullPrompt = promptTemplate
                + "\n\n" + PromptSafety.INJECTION_GUARD
                + "\n\nCV Key Points:\n" + cvKeyPoints
                + "\n\nVacancy description:\n" + PromptSafety.wrapUntrusted(description);

        log.info("CV-match (manual): computing score via {}", engine.getProviderId());
        LLMAbstractEngine.LlmAnswer answer = engine.submitFromWithModel(fullPrompt, preferredModel);

        MatchResult parsed = parseMatchResponse(answer.text(), description, "manual");
        if (!parsed.parsed()) {
            throw new IllegalStateException("LLM returned unparseable CV-match JSON");
        }
        Map<String, Object> result = new HashMap<>();
        result.put("score", parsed.score());
        result.put("matches", parsed.matches());
        result.put("differences", parsed.differences());
        result.put("requiredSkills", parsed.requiredSkills());
        return result;
    }

    /** @return {@code true} if a call to the active engine was actually made and its result (score or unparseable raw text) was saved; {@code false} if scoring was skipped (job gone, no description, engine not configured) — the caller keeps whatever {@link #lastErrors} entry was set as the reason. */
    private boolean computeAndSave(Map<String, String> payload) throws Exception {
        String jobId = payload.get("jobId");
        JobPosting job = jobPostingManager.findByJobId(jobId).orElse(null);
        if (job == null) return false;

        job = refreshBeforeScore(job);

        String description = job.getDescription();
        if (description == null || description.isBlank()) {
            log.warn("CV-match skipped for jobId={}: no description available", jobId);
            lastErrors.put(jobId, "No vacancy description available to score");
            return false;
        }

        String cvKeyPoints = jsPropertyManager.findById(CV_KEY_POINTS_KEY).map(JsProperty::getValue).orElse("");
        String promptTemplate = jsPropertyManager.findById(PROMPT_KEY).map(JsProperty::getValue)
                .orElse(defaultValuesConfig.getCvMatchPrompt());
        // Provider+model override was resolved and fixed into the payload at enqueue time — use it if
        // present rather than re-reading VACANCY_SCORE_MODEL_KEY live (a settings change since enqueue
        // must not retroactively retarget this already-queued request).
        LLMAbstractEngine engine = payload.containsKey("llmProvider")
                ? rateLimiterService.getEngine(LlmProvider.valueOf(payload.get("llmProvider")))
                : rateLimiterService.getEngine();
        String preferredModel = payload.getOrDefault("llmModel", "");

        if (!engine.isConfigured()) {
            log.warn("CV-match skipped for jobId={}: {} not configured", jobId, engine.getProviderId());
            lastErrors.put(jobId, engine.getProviderId() + " is not configured on /llm-config");
            return false;
        }

        String fullPrompt = buildPrompt(job, description, promptTemplate, cvKeyPoints);

        log.info("CV-match: computing score for jobId={} via {}", jobId, engine.getProviderId());
        // ...WithModel so the *landing* model of the cascade is recorded, not the requested one — a
        // captured fine-tuning example must name the model that actually produced the bad answer.
        LLMAbstractEngine.LlmAnswer answer = engine.submitFromWithModel(fullPrompt, preferredModel);

        applyResult(job, answer.text(), description, fullPrompt,
                engine.getProviderId().name(), answer.model());
        return true;
    }

    /**
     * The exact prompt sent to the LLM for a CV-match score. Extracted from {@code computeAndSave} so
     * the same text can be persisted verbatim on the job ({@code cv_match_last_prompt}) and reused by
     * the retrain/fine-tuning flow without recomputing it — a recomputation would silently drift the
     * moment the prompt template or CV key points are edited after the answer was produced.
     */
    public String buildPrompt(JobPosting job, String description) {
        return buildPrompt(job, description,
                jsPropertyManager.findById(PROMPT_KEY).map(JsProperty::getValue)
                        .orElse(defaultValuesConfig.getCvMatchPrompt()),
                jsPropertyManager.findById(CV_KEY_POINTS_KEY).map(JsProperty::getValue).orElse(""));
    }

    private String buildPrompt(JobPosting job, String description, String promptTemplate, String cvKeyPoints) {
        return promptTemplate
            + "\n\n" + PromptSafety.INJECTION_GUARD
            + "\n\nCV Key Points:\n" + cvKeyPoints
            + "\n\nVacancy title: " + job.getTitle()
            + "\nVacancy description:\n" + PromptSafety.wrapUntrusted(description);
    }

    /**
     * Best-effort refresh via the same single-job-refresh mechanism as the ↺ button, so the score
     * is computed against current text. Runs inside the async worker (not the request thread) so a
     * flaky/slow/rate-limited fetch never surfaces as an error on the button click — if the scraper
     * doesn't support it, or the fetch fails, or it returns no description, whatever text is already
     * stored (possibly none) is used as-is.
     */
    private JobPosting refreshBeforeScore(JobPosting job) {
        String url = job.getUrl();
        if (url == null || url.isBlank()) return job;

        JobScraper primary = null;
        for (JobScraper scraper : scrapers) {
            if (!scraper.getName().equals(job.getSource())) continue;
            primary = scraper;
            try {
                var fresh = scraper.fetchSingleJob(job.getJobId(), url);
                if (fresh.isPresent()) {
                    job = jobPostingManager.refreshJobInPlace(job, fresh.get());
                }
            } catch (Exception e) {
                log.warn("CV-match: refresh-before-score failed for jobId={}: {}", job.getJobId(), e.getMessage());
            }
            break;
        }

        if (job.getDescription() == null || job.getDescription().isBlank()) {
            job = refreshDescriptionFromOriginSite(job, url, primary);
        }
        return job;
    }

    /**
     * Some aggregators (e.g. FreeHire) surface a job whose own API has no description text, even
     * though the URL points to a site this app scrapes directly and has full content for (e.g.
     * NoFluffJobs). When the job's own scraper leaves the description blank, try any other
     * registered scraper that recognizes the URL ({@link JobScraper#supportsUrl}) and borrow its
     * description — only the description, so the job's jobId/source/title stay as discovered.
     */
    private JobPosting refreshDescriptionFromOriginSite(JobPosting job, String url, JobScraper exclude) {
        for (JobScraper scraper : scrapers) {
            if (scraper == exclude || !scraper.supportsUrl(url)) continue;
            try {
                var fresh = scraper.fetchSingleJob(job.getJobId(), url);
                if (fresh.isPresent() && fresh.get().getDescription() != null && !fresh.get().getDescription().isBlank()) {
                    job.setDescription(fresh.get().getDescription());
                    return jobPostingManager.save(job);
                }
            } catch (Exception e) {
                log.warn("CV-match: origin-site description fallback failed for jobId={} via {}: {}",
                        job.getJobId(), scraper.getName(), e.getMessage());
            }
            break;
        }
        return job;
    }

    /**
     * Persists one computation's outcome. The score/matches/differences logic is unchanged; what is
     * new is that {@code prompt}/{@code rawText}/{@code provider}/{@code model} are captured on the
     * job on <em>every</em> call, parse success or not. Previously the raw text survived only when
     * JSON parsing failed (stuffed into {@code cv_match_differences}), so a syntactically valid but
     * semantically garbage answer — exactly the kind a small local model produces and the kind worth
     * fine-tuning away — left no trace to capture later.
     */
    private void applyResult(JobPosting job, String rawText, String description,
                             String prompt, String provider, String model) {
        job.setCvMatchLastPrompt(prompt);
        job.setCvMatchLastRawResponse(rawText);
        job.setCvMatchLastProvider(provider);
        job.setCvMatchLastModel(model);

        MatchResult parsed = parseMatchResponse(rawText, description, job.getJobId());
        if (parsed.parsed()) {
            job.setCvMatchScore(parsed.score());
            job.setCvMatchMatches(parsed.matches());
            job.setCvMatchDifferences(parsed.differences());
            job.setCvMatchRequiredSkills(parsed.requiredSkills());
            job.setCvMatchComputedAt(java.time.LocalDateTime.now());
            jobPostingManager.save(job);
            log.info("CV-match: jobId={} score={}", job.getJobId(), parsed.score());
        } else {
            job.setCvMatchScore(null);
            job.setCvMatchMatchesRaw(null);
            job.setCvMatchDifferencesRaw(rawText);
            job.setCvMatchRequiredSkillsRaw(null);
            job.setCvMatchComputedAt(java.time.LocalDateTime.now());
            jobPostingManager.save(job);
        }
    }

    /** One computation's parsed outcome — shared by the persisted (per-job) and manual paths. {@code parsed=false} means {@code rawText} didn't parse as the expected JSON shape (score/matches/differences/requiredSkills are then meaningless empties). */
    private record MatchResult(Integer score, List<String> matches, List<String> differences,
                                List<String> requiredSkills, boolean parsed) {}

    /** Parses+grounds one LLM CV-match response; {@code logKey} is a jobId or {@code "manual"}, used only for log lines. */
    private MatchResult parseMatchResponse(String rawText, String description, String logKey) {
        String jsonText = rawText == null ? "" : rawText.trim();
        Matcher fence = CODE_FENCE.matcher(jsonText);
        if (fence.find()) jsonText = fence.group(1).trim();

        try {
            JsonNode node = objectMapper.readTree(jsonText);
            Integer score = node.has("score") && !node.get("score").isNull() ? node.get("score").asInt() : null;
            List<String> matches = groundedOnly(toStringList(node.get("matches")), description, logKey, "matches");
            List<String> differences = groundedOnly(toStringList(node.get("differences")), description, logKey, "differences");
            List<String> requiredSkills = groundedOnly(toStringList(node.get("requiredSkills")), description, logKey, "requiredSkills");
            return new MatchResult(score, matches, differences, requiredSkills, true);
        } catch (Exception e) {
            log.warn("CV-match: could not parse LLM response for {}, storing raw text: {}", logKey, e.getMessage());
            return new MatchResult(null, List.of(), List.of(), List.of(), false);
        }
    }

    private List<String> toStringList(JsonNode arrayNode) {
        List<String> out = new ArrayList<>();
        if (arrayNode != null && arrayNode.isArray()) {
            arrayNode.forEach(n -> out.add(n.asText()));
        }
        return out;
    }

    private List<String> groundedOnly(List<String> entries, String description, String jobId, String fieldName) {
        Set<String> normalizedDescription = TextOverlap.normalizeWords(description);
        String descriptionLower = description == null ? "" : description.toLowerCase();
        List<String> out = new ArrayList<>();
        for (String entry : entries) {
            // Word-overlap alone misses short literal tokens (AWS, SQL, Git, .NET, CI/CD) since
            // normalizeWords drops anything under 4 chars — fall back to a verbatim substring check.
            boolean grounded = TextOverlap.overlaps(entry, normalizedDescription)
                    || (entry != null && !entry.isBlank() && descriptionLower.contains(entry.toLowerCase()));
            if (grounded) {
                out.add(entry);
            } else {
                log.warn("CV-match: dropping ungrounded {} entry for jobId={}: \"{}\" (no overlap with vacancy description)",
                        fieldName, jobId, entry);
            }
        }
        return out;
    }
}

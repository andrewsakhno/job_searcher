package com.jobsearcher.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.scraper.JobScraper;
import com.jobsearcher.service.llm.LLMAbstractEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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

    public static final String DEFAULT_PROMPT =
        "You are evaluating how well a candidate's CV matches a job vacancy. "
        + "Given the candidate's key CV points and the vacancy description below, respond with "
        + "ONLY a JSON object (no markdown, no extra text) matching this schema: "
        + "{\"score\": <integer 0-100 percentage match>, \"matches\": [<short strings, one per matching point>], "
        + "\"differences\": [<short strings, one per gap or mismatch>]}. Respond in English.";
    public static final int DEFAULT_THRESHOLD_GREEN = 80;
    public static final int DEFAULT_THRESHOLD_YELLOW_LOW = 40;
    public static final int DEFAULT_THRESHOLD_YELLOW_HIGH = 60;

    private static final Pattern CODE_FENCE = Pattern.compile("```(?:json)?\\s*([\\s\\S]*?)\\s*```");

    private final JobPostingManager jobPostingManager;
    private final JsPropertyManager jsPropertyManager;
    private final RateLimiterService rateLimiterService;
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
                           List<JobScraper> scrapers) {
        this.jobPostingManager = jobPostingManager;
        this.jsPropertyManager = jsPropertyManager;
        this.rateLimiterService = rateLimiterService;
        this.scrapers = scrapers;
        rateLimiterService.registerHandler(RateLimiterService.RequestType.CV_MATCH, this::runMatchHandler);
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
        rateLimiterService.enqueuePersisted(RateLimiterService.RequestType.CV_MATCH, jobId, Map.of("jobId", jobId));
    }

    public boolean isQueued(String jobId) {
        return rateLimiterService.isJobQueued(jobId, RateLimiterService.RequestType.CV_MATCH);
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
            if (computeAndSave(jobId)) {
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

    /** @return {@code true} if a call to the active engine was actually made and its result (score or unparseable raw text) was saved; {@code false} if scoring was skipped (job gone, no description, engine not configured) — the caller keeps whatever {@link #lastErrors} entry was set as the reason. */
    private boolean computeAndSave(String jobId) throws Exception {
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
        String promptTemplate = jsPropertyManager.findById(PROMPT_KEY).map(JsProperty::getValue).orElse(DEFAULT_PROMPT);
        LLMAbstractEngine engine = rateLimiterService.getEngine();

        if (!engine.isConfigured()) {
            log.warn("CV-match skipped for jobId={}: {} not configured", jobId, engine.getProviderId());
            lastErrors.put(jobId, engine.getProviderId() + " is not configured on /llm-config");
            return false;
        }

        String fullPrompt = promptTemplate
            + "\n\nCV Key Points:\n" + cvKeyPoints
            + "\n\nVacancy title: " + job.getTitle()
            + "\nVacancy description:\n" + description;

        log.info("CV-match: computing score for jobId={} via {}", jobId, engine.getProviderId());
        String text = engine.submit(fullPrompt);

        applyResult(job, text);
        return true;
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

    private void applyResult(JobPosting job, String rawText) {
        String jsonText = rawText == null ? "" : rawText.trim();
        Matcher fence = CODE_FENCE.matcher(jsonText);
        if (fence.find()) jsonText = fence.group(1).trim();

        try {
            JsonNode node = objectMapper.readTree(jsonText);
            Integer score = node.has("score") && !node.get("score").isNull() ? node.get("score").asInt() : null;
            List<String> matches = toStringList(node.get("matches"));
            List<String> differences = toStringList(node.get("differences"));

            job.setCvMatchScore(score);
            job.setCvMatchMatches(matches);
            job.setCvMatchDifferences(differences);
            job.setCvMatchComputedAt(java.time.LocalDateTime.now());
            jobPostingManager.save(job);
            log.info("CV-match: jobId={} score={}", job.getJobId(), score);
        } catch (Exception e) {
            log.warn("CV-match: could not parse LLM response for jobId={}, storing raw text: {}",
                job.getJobId(), e.getMessage());
            job.setCvMatchScore(null);
            job.setCvMatchMatchesRaw(null);
            job.setCvMatchDifferencesRaw(rawText);
            job.setCvMatchComputedAt(java.time.LocalDateTime.now());
            jobPostingManager.save(job);
        }
    }

    private List<String> toStringList(JsonNode arrayNode) {
        List<String> out = new ArrayList<>();
        if (arrayNode != null && arrayNode.isArray()) {
            arrayNode.forEach(n -> out.add(n.asText()));
        }
        return out;
    }
}

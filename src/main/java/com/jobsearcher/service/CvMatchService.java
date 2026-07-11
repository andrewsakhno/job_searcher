package com.jobsearcher.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.manager.CvMatchQueueManager;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.CvMatchQueueEntry;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.scraper.JobScraper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Computes a CV-match score for a vacancy against the candidate's "Key Points from CV" text via
 * Gemini. Requests are queued in the {@code cv_match_queue} DB table (persisted so the queue
 * survives a restart) and drained one at a time by a dedicated daemon worker thread, mirroring
 * {@link RateLimiterService}'s own worker pattern but polling the DB instead of an in-memory
 * queue — and, like that worker, pausing (leaving queued rows untouched) while
 * {@link RateLimiterService#isQuotaExhausted()}. The actual Gemini call is routed through
 * {@link RateLimiterService#submit(List, RateLimiterService.ModelAwareTask)}, which serializes it
 * on its own dedicated lane (independent of translate/verify's rate limiting) and, on sustained
 * quota-exceeded, steps down through {@link #configuredModels()} heaviest-to-lightest rather than
 * failing the job outright — see that method and {@code RateLimiterService}'s Javadoc for the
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
    public static final String GEMINI_API_KEY_KEY = "gemini_api_key";
    public static final String GEMINI_MODELS_KEY = "gemini_models";

    public static final String DEFAULT_PROMPT =
        "You are evaluating how well a candidate's CV matches a job vacancy. "
        + "Given the candidate's key CV points and the vacancy description below, respond with "
        + "ONLY a JSON object (no markdown, no extra text) matching this schema: "
        + "{\"score\": <integer 0-100 percentage match>, \"matches\": [<short strings, one per matching point>], "
        + "\"differences\": [<short strings, one per gap or mismatch>]}.";
    public static final int DEFAULT_THRESHOLD_GREEN = 80;
    public static final int DEFAULT_THRESHOLD_YELLOW_LOW = 40;
    public static final int DEFAULT_THRESHOLD_YELLOW_HIGH = 60;

    private static final Pattern CODE_FENCE = Pattern.compile("```(?:json)?\\s*([\\s\\S]*?)\\s*```");
    private static final long POLL_INTERVAL_MS = 2000L;

    private final JobPostingManager jobPostingManager;
    private final CvMatchQueueManager queueManager;
    private final JsPropertyManager jsPropertyManager;
    private final RateLimiterService rateLimiterService;
    private final RestTemplate restTemplate;
    private final List<JobScraper> scrapers;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Thread worker;
    private volatile boolean running = true;
    private final AtomicBoolean paused = new AtomicBoolean(false);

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
                           CvMatchQueueManager queueManager,
                           JsPropertyManager jsPropertyManager,
                           RateLimiterService rateLimiterService,
                           RestTemplate restTemplate,
                           List<JobScraper> scrapers) {
        this.jobPostingManager = jobPostingManager;
        this.queueManager = queueManager;
        this.jsPropertyManager = jsPropertyManager;
        this.rateLimiterService = rateLimiterService;
        this.restTemplate = restTemplate;
        this.scrapers = scrapers;
        this.worker = new Thread(this::pollLoop, "cv-match-queue-worker");
        this.worker.setDaemon(true);
        this.worker.start();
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
     * (the worker leaves queued rows untouched during this window too, see {@link #pollLoop}) or,
     * once picked up, fail the same cascade again. The `/vacancies` page's red banner is the
     * user-facing signal for this state; this is the enforcement side of it.
     */
    public void enqueue(String jobId) {
        if (rateLimiterService.isQuotaExhausted()) {
            log.info("CV-match enqueue skipped for jobId={}: Gemini quota exhausted until {}",
                    jobId, Instant.ofEpochMilli(rateLimiterService.getQuotaExhaustedUntilMillis()));
            return;
        }
        queueManager.enqueue(jobId);
    }

    public boolean isQueued(String jobId) {
        return queueManager.isQueued(jobId);
    }

    /**
     * One queued CV-match request, with its 0-indexed FIFO position (how many requests are ahead
     * of it) and a rough ETA based on that position.
     */
    public record QueueItem(String jobId, int position, long etaSeconds) {}

    /**
     * All currently-queued CV-match requests, oldest (next to run) first, each annotated with its
     * queue position and an approximate "seconds until invoked" — position times the configured
     * rate-limit interval. Approximate only: doesn't account for in-flight Gemini call latency.
     */
    public List<QueueItem> queueSnapshot() {
        List<CvMatchQueueEntry> ordered = queueManager.findAllOrdered();
        long intervalSecs = rateLimiterService.getIntervalSecs();
        List<QueueItem> result = new ArrayList<>();
        for (int i = 0; i < ordered.size(); i++) {
            result.add(new QueueItem(ordered.get(i).getJobId(), i, i * intervalSecs));
        }
        return result;
    }

    /** The reason the last computation attempt for this jobId failed or was skipped, or {@code null} if there wasn't one (or it since succeeded). */
    public String getLastError(String jobId) {
        return lastErrors.get(jobId);
    }

    public void clear(String jobId) {
        queueManager.remove(jobId);
        lastErrors.remove(jobId);
        jobPostingManager.findByJobId(jobId).ifPresent(job -> {
            job.setCvMatchScore(null);
            job.setCvMatchMatchesRaw(null);
            job.setCvMatchDifferencesRaw(null);
            job.setCvMatchComputedAt(null);
            jobPostingManager.save(job);
        });
    }

    /** Pauses/resumes the queue worker. While paused, queued rows are left untouched — nothing is processed or removed. */
    public void setPaused(boolean value) {
        paused.set(value);
    }

    public boolean isPaused() {
        return paused.get();
    }

    /** Stops any further draining and wipes every pending row (does not affect a computation already in flight). */
    public void clearQueue() {
        queueManager.clear();
    }

    private void pollLoop() {
        while (running) {
            try {
                if (paused.get() || rateLimiterService.isQuotaExhausted()) {
                    Thread.sleep(POLL_INTERVAL_MS);
                    continue;
                }
                List<CvMatchQueueEntry> queued = queueManager.findAllOrdered();
                if (queued.isEmpty()) {
                    Thread.sleep(POLL_INTERVAL_MS);
                    continue;
                }
                String jobId = queued.get(0).getJobId();
                try {
                    if (computeAndSave(jobId)) {
                        lastErrors.remove(jobId);
                    }
                } catch (Exception e) {
                    Throwable cause = e.getCause() != null ? e.getCause() : e;
                    String message = RateLimiterService.responseBodyOrMessage(cause);
                    log.warn("CV-match computation failed for jobId={}: {}", jobId, message);
                    lastErrors.put(jobId, message);
                } finally {
                    queueManager.remove(jobId);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                log.warn("CV-match queue worker loop error: {}", e.getMessage());
            }
        }
    }

    /** @return {@code true} if a Gemini call was actually made and its result (score or unparseable raw text) was saved; {@code false} if scoring was skipped (job gone, no description, no key/model configured) — the caller keeps whatever {@link #lastErrors} entry was set as the reason. */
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
        List<String> models = configuredModels();

        if (currentApiKey().isBlank() || models.isEmpty()) {
            log.warn("CV-match skipped for jobId={}: Gemini API key/model not configured", jobId);
            lastErrors.put(jobId, "Gemini API key or model not configured");
            return false;
        }

        String fullPrompt = promptTemplate
            + "\n\nCV Key Points:\n" + cvKeyPoints
            + "\n\nVacancy title: " + job.getTitle()
            + "\nVacancy description:\n" + description;

        Map<String, Object> requestBody = Map.of(
            "contents", List.of(Map.of("parts", List.of(Map.of("text", fullPrompt))))
        );
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);

        log.info("CV-match: computing score for jobId={}", jobId);
        @SuppressWarnings("unchecked")
        Map<String, Object> response = rateLimiterService.submit(models, (model) -> {
            // Re-read on every attempt (not just once before submit) so a key rotated on
            // /gemini-config mid-retry takes effect on this task's very next attempt, rather than
            // only once the whole quota-backoff cascade for this job finishes or fails.
            String url = "https://generativelanguage.googleapis.com/v1beta/models/"
                + model + ":generateContent?key=" + currentApiKey();
            return restTemplate.postForObject(url, new HttpEntity<>(requestBody, headers), Map.class);
        }).get();
        String text = extractText(response);

        applyResult(job, text);
        return true;
    }

    /** Reads the current Gemini API key fresh from `js_properties` — never cached, so a key rotated on `/gemini-config` applies to the very next Gemini call, including a retry mid quota-backoff. */
    private String currentApiKey() {
        return jsPropertyManager.findById(GEMINI_API_KEY_KEY).map(JsProperty::getValue).orElse("");
    }

    /**
     * The model cascade chosen on `/gemini-config` (`js_properties` key {@code gemini_models},
     * comma-separated, in the order the user checked them there — that order is heaviest model
     * first, lightest last; {@link RateLimiterService} steps down this list on sustained
     * quota-exceeded). The models.list response's `name` field is already prefixed
     * ("models/gemini-2.5-flash") — strip it before rebuilding the generateContent URL.
     */
    private List<String> configuredModels() {
        return jsPropertyManager.findById(GEMINI_MODELS_KEY).map(JsProperty::getValue).stream()
            .flatMap(csv -> Arrays.stream(csv.split(",")))
            .map(String::trim)
            .filter(m -> !m.isEmpty())
            .map(m -> m.startsWith("models/") ? m.substring("models/".length()) : m)
            .toList();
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

        for (JobScraper scraper : scrapers) {
            if (!scraper.getName().equals(job.getSource())) continue;
            try {
                var fresh = scraper.fetchSingleJob(job.getJobId(), url);
                if (fresh.isPresent()) {
                    return jobPostingManager.refreshJobInPlace(job, fresh.get());
                }
            } catch (Exception e) {
                log.warn("CV-match: refresh-before-score failed for jobId={}: {}", job.getJobId(), e.getMessage());
            }
            break;
        }
        return job;
    }

    @SuppressWarnings("unchecked")
    private String extractText(Map<String, Object> response) {
        var candidates = (List<Map<String, Object>>) response.get("candidates");
        var content = (Map<String, Object>) candidates.get(0).get("content");
        var parts = (List<Map<String, Object>>) content.get("parts");
        return (String) parts.get(0).get("text");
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
            log.warn("CV-match: could not parse Gemini response for jobId={}, storing raw text: {}",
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

    @PreDestroy
    public void shutdown() {
        running = false;
        worker.interrupt();
    }
}

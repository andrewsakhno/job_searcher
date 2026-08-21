package com.jobsearcher.service;

import com.jobsearcher.config.DefaultValuesConfig;
import com.jobsearcher.manager.FacebookPostManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.manager.ModelOverrideManager;
import com.jobsearcher.model.FacebookPost;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.service.llm.LLMAbstractEngine;
import com.jobsearcher.service.llm.LlmProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Computes the 3-6 word "gist" shown by the summarize widget in the FB Groups table's "Опубликовано"
 * column. Structurally a smaller sibling of {@link VacancyDeviationService}: same persisted-queue
 * idiom keyed by the post's own id ({@link RateLimiterService#enqueuePersisted}, dedup via
 * {@link RateLimiterService#isJobQueued}), same active-engine call, same in-memory last-error map —
 * but the result is a short plain-text gist rather than parsed JSON, and the queue key doubles as the
 * durable "task state in the DB" (the persisted queue row), while the finished result lands on
 * {@link FacebookPost#getSummaryText()}.
 */
@Service
public class FacebookPostSummaryService {

    private static final Logger log = LoggerFactory.getLogger(FacebookPostSummaryService.class);

    public static final String PROMPT_KEY = "facebook_post_summary_prompt";

    /** Per-request-type model override for the FB post summarizer — {@code "PROVIDER|MODEL"} composite (see {@link RateLimiterService#splitModelOverride}), resolved and fixed into the queue payload at enqueue time. Configured on {@code /llm-config}. */
    public static final String MODEL_OVERRIDE_KEY = "fb_post_summary_model_override";

    private final FacebookPostManager facebookPostManager;
    private final JsPropertyManager jsPropertyManager;
    private final ModelOverrideManager modelOverrideManager;
    private final RateLimiterService rateLimiterService;
    private final DefaultValuesConfig defaultValuesConfig;

    /** Same tradeoff as {@link VacancyDeviationService#lastErrors}: in-memory only, lets the button show *why* a computation failed. */
    private final Map<String, String> lastErrors = new ConcurrentHashMap<>();

    public FacebookPostSummaryService(FacebookPostManager facebookPostManager, JsPropertyManager jsPropertyManager,
                                       ModelOverrideManager modelOverrideManager, RateLimiterService rateLimiterService,
                                       DefaultValuesConfig defaultValuesConfig) {
        this.facebookPostManager = facebookPostManager;
        this.jsPropertyManager = jsPropertyManager;
        this.modelOverrideManager = modelOverrideManager;
        this.rateLimiterService = rateLimiterService;
        this.defaultValuesConfig = defaultValuesConfig;
        rateLimiterService.registerHandler(RateLimiterService.RequestType.SUMMARIZE_FB_POST, this::runHandler);
    }

    public void enqueue(Long postId) {
        enqueue(postId, "webapp:FacebookPostSummaryService (\"Summarize\" widget on the FB Groups Recent-activity pill)");
    }

    private void enqueue(Long postId, String source) {
        String id = String.valueOf(postId);
        if (rateLimiterService.isQuotaExhausted()) {
            log.info("FB post summarize enqueue skipped for postId={}: quota exhausted", postId);
            return;
        }
        if (rateLimiterService.isJobQueued(id, RateLimiterService.RequestType.SUMMARIZE_FB_POST)) return;
        lastErrors.remove(id);
        String[] override = RateLimiterService.splitModelOverride(
                modelOverrideManager.findValueByKey(MODEL_OVERRIDE_KEY).orElse(""));
        Map<String, String> payload = new HashMap<>();
        payload.put("jobId", id);
        payload.put("source", source);
        if (!override[0].isEmpty()) {
            payload.put("llmProvider", override[0]);
            payload.put("llmModel", override[1]);
        }
        rateLimiterService.enqueuePersisted(RateLimiterService.RequestType.SUMMARIZE_FB_POST, id, payload);
    }

    /**
     * Background counterpart to {@link #enqueue}, called once per freshly-ingested post (see
     * {@code ExtensionApiController#ingestFacebookPosts}) so the gist is computed automatically
     * without the user pressing the summarize star. Only fires for genuine first-timers: skipped if
     * the post already has a summary, or if the user already dismissed one via the "×"
     * ({@link FacebookPostManager#clearSummary}) — an explicit clear must stick until the user asks
     * for a summary again themselves.
     */
    public void enqueueIfEligible(Long postId) {
        facebookPostManager.findById(postId).ifPresent(post -> {
            if (post.isDeleted() || post.isSummaryCleared() || post.getSummaryText() != null) return;
            if (post.getText() == null || post.getText().isBlank()) return;
            enqueue(postId, "webapp:FacebookPostSummaryService (background auto-summarize on ingest)");
        });
    }

    /**
     * Backfill counterpart to {@link #enqueueIfEligible}: queues every existing post still missing a
     * summary (not just freshly-ingested ones) — e.g. posts that predate this feature, or that were
     * skipped at ingest time because {@link RateLimiterService#isQuotaExhausted()} was true then. Safe
     * to call repeatedly (see {@code FacebookPostQueueBackfillRunner}): re-checks eligibility and
     * queue-dedup per id via {@link #enqueueIfEligible}, so an already-queued or already-summarized
     * post is a no-op.
     */
    public void enqueueAllEligible() {
        for (Long postId : facebookPostManager.findIdsMissingSummary()) {
            enqueueIfEligible(postId);
        }
    }

    public boolean isQueued(Long postId) {
        return rateLimiterService.isJobQueued(String.valueOf(postId), RateLimiterService.RequestType.SUMMARIZE_FB_POST);
    }

    /** Post ids with a summarize request currently queued/running — lets a page load restore a "waiting…" button state without a per-row round-trip, see {@link com.jobsearcher.web.FacebookGroupsController}. */
    public Set<String> queuedPostIds() {
        return rateLimiterService.queuedJobIds(RateLimiterService.RequestType.SUMMARIZE_FB_POST);
    }

    public String getLastError(Long postId) {
        return lastErrors.get(String.valueOf(postId));
    }

    /** Clears any queued request and the stored gist — the "×" on the summary panel, so it can be regenerated from scratch. */
    public void clear(Long postId) {
        String id = String.valueOf(postId);
        rateLimiterService.removeQueued(id);
        lastErrors.remove(id);
        facebookPostManager.clearSummary(postId);
    }

    private Map<String, Object> runHandler(Map<String, String> payload) throws Exception {
        String postId = payload.get("jobId");
        try {
            computeAndSave(Long.valueOf(postId), payload);
            lastErrors.remove(postId);
            return Map.of("postId", postId);
        } catch (Exception e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            String message = RateLimiterService.responseBodyOrMessage(cause);
            log.warn("FB post summarize failed for postId={}: {}", postId, message);
            lastErrors.put(postId, message);
            throw e;
        }
    }

    private void computeAndSave(Long postId, Map<String, String> payload) throws Exception {
        FacebookPost post = facebookPostManager.findById(postId)
                .orElseThrow(() -> new IllegalStateException("Post not found"));

        String text = post.getText();
        if (text == null || text.isBlank()) {
            throw new IllegalStateException("Post has no text to summarize");
        }

        // Provider+model override fixed into the payload at enqueue time (see MODEL_OVERRIDE_KEY);
        // falls back to the globally-active engine's own cascade if absent.
        LLMAbstractEngine engine = payload.containsKey("llmProvider")
                ? rateLimiterService.getEngine(LlmProvider.valueOf(payload.get("llmProvider")))
                : rateLimiterService.getEngine();
        if (!engine.isConfigured()) {
            throw new IllegalStateException(engine.getProviderId() + " is not configured on /llm-config");
        }
        String model = payload.getOrDefault("llmModel", "");

        String promptTemplate = jsPropertyManager.findById(PROMPT_KEY).map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(defaultValuesConfig.getFacebookPostSummaryPrompt());
        String fullPrompt = promptTemplate + "\n\n" + PromptSafety.INJECTION_GUARD + "\n\n" + PromptSafety.wrapUntrusted(text);

        log.info("FB post summarize: computing for postId={} via {}", postId, engine.getProviderId());
        LLMAbstractEngine.LlmAnswer answer = engine.submitFromWithModel(fullPrompt, model);

        facebookPostManager.saveSummary(postId, cleanSummary(answer.text()));
    }

    /** Max words kept from the model's answer — a hard backstop for {@link #MAX_SUMMARY_WORDS}, since the prompt's "3-6 words" instruction is advisory and some models ignore it. */
    private static final int MAX_SUMMARY_WORDS = 6;

    /** Strips wrapping quotes, keeps only the first line, and caps word count, protecting the "3-6 words" UI contract from a model that ignores the length instruction, wraps the answer in quotes/an extra line, or pads it with a full sentence. */
    private static String cleanSummary(String raw) {
        if (raw == null) return "";
        String cleaned = raw.trim();
        int newline = cleaned.indexOf('\n');
        if (newline >= 0) cleaned = cleaned.substring(0, newline).trim();
        if (cleaned.length() > 1 && cleaned.startsWith("\"") && cleaned.endsWith("\"")) {
            cleaned = cleaned.substring(1, cleaned.length() - 1).trim();
        }
        String[] words = cleaned.split("\\s+");
        if (words.length > MAX_SUMMARY_WORDS) {
            cleaned = String.join(" ", java.util.Arrays.copyOfRange(words, 0, MAX_SUMMARY_WORDS)).trim();
            if (cleaned.endsWith(",") || cleaned.endsWith(".")) {
                cleaned = cleaned.substring(0, cleaned.length() - 1);
            }
            cleaned += "…";
        }
        return cleaned;
    }
}

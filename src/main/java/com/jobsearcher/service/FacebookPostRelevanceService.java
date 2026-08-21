package com.jobsearcher.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.config.DefaultValuesConfig;
import com.jobsearcher.manager.FacebookPostManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.manager.ModelOverrideManager;
import com.jobsearcher.model.FacebookPost;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.service.llm.LLMAbstractEngine;
import com.jobsearcher.service.llm.LlmProvider;
import com.jobsearcher.service.llm.SamplingOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Computes the 0-100 "how needed is this post" score shown by the relevance widget next to the
 * summarize star in the FB Groups table's "Опубликовано" column. Structurally a sibling of
 * {@link FacebookPostSummaryService} (same persisted-queue idiom, same active-engine call, same
 * in-memory last-error map), but grounds its prompt with the {@code k} tagged
 * {@link com.jobsearcher.model.FacebookTopicTag} topics most semantically similar to the post — see
 * {@link FacebookTopicTagEmbeddingService#findTopK} — instead of dumping the whole tag list, and
 * expects code-fence-tolerant JSON back, same parsing idiom as {@link VacancyDeviationService}.
 */
@Service
public class FacebookPostRelevanceService {

    private static final Logger log = LoggerFactory.getLogger(FacebookPostRelevanceService.class);

    public static final String PROMPT_KEY = "facebook_post_relevance_prompt";

    /** Per-request-type model override for the FB post relevance scorer — {@code "PROVIDER|MODEL"} composite (see {@link RateLimiterService#splitModelOverride}), resolved and fixed into the queue payload at enqueue time. Configured on {@code /llm-config}. */
    public static final String MODEL_OVERRIDE_KEY = "fb_post_relevance_model_override";

    /** How many nearest tagged topics ground the prompt — small on purpose, a handful of the closest matches is more useful signal than a long, diluted list. */
    private static final int TOP_K_TOPICS = 8;

    private static final int MAX_REASON_LENGTH = 300;

    /** Near-zero rather than exactly 0 — some providers treat 0 as "unset"/still sample; this is low enough that re-scoring the same post converges without flattening the model to a single always-picked token. Paired with a per-post seed (see {@link #computeAndSave}) for determinism. */
    private static final double SCORING_TEMPERATURE = 0.1;

    private static final Pattern CODE_FENCE = Pattern.compile("```(?:json)?\\s*([\\s\\S]*?)\\s*```");

    private final FacebookPostManager facebookPostManager;
    private final FacebookTopicTagEmbeddingService topicTagEmbeddingService;
    private final JsPropertyManager jsPropertyManager;
    private final ModelOverrideManager modelOverrideManager;
    private final RateLimiterService rateLimiterService;
    private final DefaultValuesConfig defaultValuesConfig;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** Same tradeoff as {@link FacebookPostSummaryService}'s own last-error map: in-memory only, lets the button show *why* a computation failed. */
    private final Map<String, String> lastErrors = new ConcurrentHashMap<>();

    public FacebookPostRelevanceService(FacebookPostManager facebookPostManager,
                                         FacebookTopicTagEmbeddingService topicTagEmbeddingService,
                                         JsPropertyManager jsPropertyManager,
                                         ModelOverrideManager modelOverrideManager,
                                         RateLimiterService rateLimiterService,
                                         DefaultValuesConfig defaultValuesConfig) {
        this.facebookPostManager = facebookPostManager;
        this.topicTagEmbeddingService = topicTagEmbeddingService;
        this.jsPropertyManager = jsPropertyManager;
        this.modelOverrideManager = modelOverrideManager;
        this.rateLimiterService = rateLimiterService;
        this.defaultValuesConfig = defaultValuesConfig;
        rateLimiterService.registerHandler(RateLimiterService.RequestType.RELEVANCE_FB_POST, this::runHandler);
    }

    public void enqueue(Long postId) {
        enqueue(postId, "webapp:FacebookPostRelevanceService (\"Analyze relevance\" widget on the FB Groups Recent-activity pill)");
    }

    private void enqueue(Long postId, String source) {
        String id = String.valueOf(postId);
        if (rateLimiterService.isQuotaExhausted()) {
            log.info("FB post relevance enqueue skipped for postId={}: quota exhausted", postId);
            return;
        }
        if (rateLimiterService.isJobQueued(id, RateLimiterService.RequestType.RELEVANCE_FB_POST)) return;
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
        rateLimiterService.enqueuePersisted(RateLimiterService.RequestType.RELEVANCE_FB_POST, id, payload);
    }

    /**
     * Background counterpart to {@link #enqueue}, called once per freshly-ingested post (see
     * {@code ExtensionApiController#ingestFacebookPosts}) so relevance scoring happens automatically
     * without the user pressing the "analyze relevance" icon. Only fires for genuine first-timers:
     * skipped if the post already has a score, or if the user already dismissed a verdict via the
     * "×" ({@link FacebookPostManager#clearRelevance}) — an explicit clear must stick until the user
     * asks for analysis again themselves.
     */
    public void enqueueIfEligible(Long postId) {
        facebookPostManager.findById(postId).ifPresent(post -> {
            if (post.isDeleted() || post.isHidden() || post.isRelevanceCleared() || post.getRelevanceScore() != null) return;
            if (post.getText() == null || post.getText().isBlank()) return;
            enqueue(postId, "webapp:FacebookPostRelevanceService (background auto-analysis on ingest)");
        });
    }

    /**
     * Backfill counterpart to {@link #enqueueIfEligible}: queues every existing post still missing a
     * relevance score (not just freshly-ingested ones) — e.g. posts that predate this feature, or
     * that were skipped at ingest time because {@link RateLimiterService#isQuotaExhausted()} was true
     * then. Safe to call repeatedly (see {@code FacebookPostQueueBackfillRunner}): re-checks
     * eligibility and queue-dedup per id via {@link #enqueueIfEligible}, so an already-queued or
     * already-scored post is a no-op.
     */
    public void enqueueAllEligible() {
        for (Long postId : facebookPostManager.findIdsMissingRelevance()) {
            enqueueIfEligible(postId);
        }
    }

    public boolean isQueued(Long postId) {
        return rateLimiterService.isJobQueued(String.valueOf(postId), RateLimiterService.RequestType.RELEVANCE_FB_POST);
    }

    /** Post ids with a relevance request currently queued/running — lets a page load restore a "waiting…" button state without a per-row round-trip, see {@link com.jobsearcher.web.FacebookGroupsController}. */
    public Set<String> queuedPostIds() {
        return rateLimiterService.queuedJobIds(RateLimiterService.RequestType.RELEVANCE_FB_POST);
    }

    public String getLastError(Long postId) {
        return lastErrors.get(String.valueOf(postId));
    }

    /** Clears any queued request and the stored verdict — the "×" on the relevance badge, so it can be regenerated from scratch. */
    public void clear(Long postId) {
        String id = String.valueOf(postId);
        rateLimiterService.removeQueued(id);
        lastErrors.remove(id);
        facebookPostManager.clearRelevance(postId);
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
            log.warn("FB post relevance scoring failed for postId={}: {}", postId, message);
            lastErrors.put(postId, message);
            throw e;
        }
    }

    private void computeAndSave(Long postId, Map<String, String> payload) throws Exception {
        FacebookPost post = facebookPostManager.findById(postId)
                .orElseThrow(() -> new IllegalStateException("Post not found"));

        String text = post.getText();
        if (text == null || text.isBlank()) {
            throw new IllegalStateException("Post has no text to score");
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

        List<FacebookTopicTagEmbeddingService.ScoredTopic> topics = topicTagEmbeddingService.findTopK(text, TOP_K_TOPICS);

        String promptTemplate = jsPropertyManager.findById(PROMPT_KEY).map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(defaultValuesConfig.getFacebookPostRelevancePrompt());
        String fullPrompt = promptTemplate + "\n\n" + PromptSafety.INJECTION_GUARD
                + "\n\n" + buildTopicsBlock(topics)
                + "\n\nPost:\n" + PromptSafety.wrapUntrusted(text);

        log.info("FB post relevance: computing for postId={} against {} tagged topic(s) via {}", postId, topics.size(), engine.getProviderId());
        // A judgment score, not free text: pin a low temperature and a per-post fixed seed so
        // re-analyzing the same post converges on (close to) the same score/reason instead of the
        // provider's default sampling giving a different verdict on every run.
        LLMAbstractEngine.LlmAnswer answer = engine.submitFromWithModel(fullPrompt, model, SamplingOptions.of(SCORING_TEMPERATURE, postId));

        applyResult(postId, answer.text());
    }

    private static String buildTopicsBlock(List<FacebookTopicTagEmbeddingService.ScoredTopic> topics) {
        if (topics.isEmpty()) {
            return "Tagged topics: none available yet.";
        }
        StringBuilder sb = new StringBuilder("Tagged topics (closest matches to this post):\n");
        for (FacebookTopicTagEmbeddingService.ScoredTopic topic : topics) {
            sb.append(topic.positive() ? "+ " : "- ").append(topic.text()).append('\n');
        }
        return sb.toString();
    }

    private void applyResult(Long postId, String rawText) {
        String jsonText = rawText == null ? "" : rawText.trim();
        Matcher fence = CODE_FENCE.matcher(jsonText);
        if (fence.find()) jsonText = fence.group(1).trim();

        JsonNode node;
        try {
            node = objectMapper.readTree(jsonText);
        } catch (Exception e) {
            throw new IllegalStateException("Could not parse relevance verdict from model response", e);
        }
        if (!node.has("score") || node.get("score").isNull()) {
            throw new IllegalStateException("Model response had no relevance score");
        }

        int score = clamp(node.get("score").asInt());
        String reason = node.has("reason") && !node.get("reason").isNull() ? node.get("reason").asText() : null;
        if (reason != null && reason.length() > MAX_REASON_LENGTH) {
            reason = reason.substring(0, MAX_REASON_LENGTH) + "…";
        }

        facebookPostManager.saveRelevance(postId, score, reason);
        log.info("FB post relevance: postId={} score={}", postId, score);
    }

    private static int clamp(int value) {
        return Math.max(0, Math.min(100, value));
    }
}

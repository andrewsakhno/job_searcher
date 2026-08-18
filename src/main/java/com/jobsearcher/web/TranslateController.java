package com.jobsearcher.web;

import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.manager.FacebookPostManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.manager.ModelOverrideManager;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.service.RateLimiterService;
import com.jobsearcher.service.llm.LLMAbstractEngine;
import com.jobsearcher.service.llm.LlmProvider;
import jakarta.annotation.PreDestroy;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@RestController
@RequestMapping("/api/translate")
public class TranslateController {

    private static final Logger log = LoggerFactory.getLogger(TranslateController.class);

    /** Per-request-type model override for translation — {@code "PROVIDER|MODEL"} composite (see {@link RateLimiterService#splitModelOverride}), resolved and fixed into the queue payload at enqueue time. */
    public static final String MODEL_OVERRIDE_KEY = "translate_model_override";

    /** Payload key an FB Groups translate request carries its source post's id under — set only by {@link #enqueueForFbPost}, see {@link #runTranslate}/{@link #sweepPendingRequests}. */
    private static final String FB_POST_ID_PAYLOAD_KEY = "postId";

    /** How often {@link #sweepPendingRequests} checks {@link RateLimiterService#pollResult} for a terminal result — the same cadence the old client-side {@code pollGeminiRequest} polled at, just moved server-side and with no give-up timeout. */
    private static final long POLL_INTERVAL_MS = 1000L;

    private final JobSearcherProperties props;
    private final RateLimiterService rateLimiterService;
    private final ModelOverrideManager modelOverrideManager;
    private final JsPropertyManager jsPropertyManager;
    private final FacebookPostManager facebookPostManager;

    /** Open SSE subscriptions per request id, pushed to once {@link RateLimiterService#pollResult} leaves PENDING — see {@link #streamTranslate}/{@link #sweepPendingRequests}. */
    private final Map<String, List<SseEmitter>> streamSubscribers = new ConcurrentHashMap<>();

    /** Request id -> FB Groups post id, for requests started via {@link #enqueueForFbPost} — lets {@link #sweepPendingRequests} clear {@code facebook_posts.translate_task_id} on failure even with nobody subscribed to watch it (the success case is written back synchronously inside {@link #runTranslate} instead, since that always runs regardless of subscribers). */
    private final Map<String, Long> fbPostTaskOwners = new ConcurrentHashMap<>();

    private final ScheduledExecutorService sseScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "translate-sse-poller");
        t.setDaemon(true);
        return t;
    });

    public TranslateController(JobSearcherProperties props, RateLimiterService rateLimiterService,
                               ModelOverrideManager modelOverrideManager, JsPropertyManager jsPropertyManager,
                               FacebookPostManager facebookPostManager) {
        this.props = props;
        this.rateLimiterService = rateLimiterService;
        this.modelOverrideManager = modelOverrideManager;
        this.jsPropertyManager = jsPropertyManager;
        this.facebookPostManager = facebookPostManager;
        rateLimiterService.registerHandler(RateLimiterService.RequestType.TRANSLATE, this::runTranslate);
        sseScheduler.scheduleWithFixedDelay(this::sweepPendingRequests, POLL_INTERVAL_MS, POLL_INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    public void shutdown() {
        sseScheduler.shutdownNow();
    }

    /** `js_properties` key holding the user-edited override for one named translate prompt ({@code application.yml}'s {@code job-searcher.translate.prompts.<promptKey>.text}) — unset/blank falls back to that yml text. Unlike every other prompt in the app, translate has several named prompts (per language/style) instead of one, so each gets its own override row rather than a single {@code PROMPT_KEY} constant. */
    public static String promptOverrideKey(String promptKey) {
        return "translate_prompt_override_" + promptKey;
    }

    @GetMapping("/prompts")
    public List<Map<String, String>> getPrompts() {
        return props.getTranslate().getPrompts().entrySet().stream()
                .map(e -> Map.of("key", e.getKey(), "label", e.getValue().getLabel()))
                .toList();
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> translate(@RequestBody Map<String, String> request) {
        String text = request.get("text");
        String promptKey = request.get("promptKey");

        if (text == null || text.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Text is empty"));
        }

        var translateConfig = props.getTranslate();
        if (translateConfig.getPrompts().get(promptKey) == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "Unknown prompt key: " + promptKey));
        }

        log.info("Translate: promptKey={}, textLength={}", promptKey, text.length());
        String[] override = RateLimiterService.splitModelOverride(
                modelOverrideManager.findValueByKey(MODEL_OVERRIDE_KEY).orElse(""));
        Map<String, String> payload = new HashMap<>();
        payload.put("text", text);
        payload.put("promptKey", promptKey);
        payload.put("source", "webapp:TranslateController#translate (UI translate action, promptKey=" + promptKey + ")");
        if (!override[0].isEmpty()) {
            payload.put("llmProvider", override[0]);
            payload.put("llmModel", override[1]);
        }
        String id = rateLimiterService.enqueuePersisted(RateLimiterService.RequestType.TRANSLATE, payload);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("id", id));
    }

    @GetMapping("/{id}")
    public ResponseEntity<Map<String, Object>> pollTranslate(@PathVariable String id) {
        return rateLimiterService.pollResult(id)
                .map(r -> ResponseEntity.ok(buildResultBody(r)))
                .orElse(ResponseEntity.ok(Map.of("status", "PENDING")));
    }

    /**
     * Pushes the result of a persisted translate request once it leaves PENDING, instead of the
     * client polling {@link #pollTranslate} on a fixed interval and giving up after a hard timeout
     * (the old {@code pollGeminiRequest} behaviour, which surfaced "Timed out waiting for Gemini
     * response" even though the backend job was still running fine — a slow local Ollama model can
     * legitimately take longer than that timeout). No emitter timeout ({@code new SseEmitter(0L)}):
     * the request is durably queued regardless of whether anyone is watching, so there's nothing to
     * give up on here either. If the result is already available (e.g. this is a reconnect shortly
     * after completion, still inside {@link RateLimiterService}'s result-cache TTL) it's sent
     * immediately without registering a subscription at all.
     */
    @GetMapping(path = "/{id}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamTranslate(@PathVariable String id) {
        SseEmitter emitter = new SseEmitter(0L);
        Optional<RateLimiterService.PersistedResult> existing = rateLimiterService.pollResult(id);
        if (existing.isPresent()) {
            sendAndComplete(emitter, existing.get());
            return emitter;
        }
        streamSubscribers.computeIfAbsent(id, k -> new CopyOnWriteArrayList<>()).add(emitter);
        Runnable cleanup = () -> {
            List<SseEmitter> list = streamSubscribers.get(id);
            if (list != null) {
                list.remove(emitter);
                if (list.isEmpty()) streamSubscribers.remove(id, list);
            }
        };
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(e -> cleanup.run());
        return emitter;
    }

    private void sendAndComplete(SseEmitter emitter, RateLimiterService.PersistedResult result) {
        try {
            emitter.send(SseEmitter.event().name("result").data(buildResultBody(result), MediaType.APPLICATION_JSON));
            emitter.complete();
        } catch (IOException e) {
            emitter.completeWithError(e);
        }
    }

    private Map<String, Object> buildResultBody(RateLimiterService.PersistedResult r) {
        Map<String, Object> body = new HashMap<>();
        body.put("status", r.status());
        if ("DONE".equals(r.status())) {
            body.putAll(r.result());
        } else {
            body.put("error", "Gemini API error: " + r.error());
        }
        return body;
    }

    /**
     * Enqueues a "to-russian" translate request on behalf of one FB Groups post — see
     * {@link com.jobsearcher.web.FacebookGroupsController#translatePost}. Threading the post's id
     * through as {@link #FB_POST_ID_PAYLOAD_KEY} lets {@link #runTranslate} write the result straight
     * onto {@code facebook_posts} once it completes, so the pending state (and the eventual result)
     * survives a page reload — or the tab being closed entirely — without any client-side bookkeeping.
     */
    public String enqueueForFbPost(Long postId, String text) {
        String[] override = RateLimiterService.splitModelOverride(
                modelOverrideManager.findValueByKey(MODEL_OVERRIDE_KEY).orElse(""));
        Map<String, String> payload = new HashMap<>();
        payload.put("text", text);
        payload.put("promptKey", "to-russian");
        payload.put(FB_POST_ID_PAYLOAD_KEY, String.valueOf(postId));
        payload.put("source", "webapp:TranslateController#enqueueForFbPost (FB Groups post auto-translate to Russian)");
        if (!override[0].isEmpty()) {
            payload.put("llmProvider", override[0]);
            payload.put("llmModel", override[1]);
        }
        String id = rateLimiterService.enqueuePersisted(RateLimiterService.RequestType.TRANSLATE, payload);
        fbPostTaskOwners.put(id, postId);
        return id;
    }

    private Map<String, Object> runTranslate(Map<String, String> payload) throws Exception {
        String text = payload.get("text");
        String promptKey = payload.get("promptKey");

        var promptConfig = props.getTranslate().getPrompts().get(promptKey);
        String promptText = jsPropertyManager.findById(promptOverrideKey(promptKey)).map(JsProperty::getValue)
                .filter(v -> !v.isBlank()).orElse(promptConfig.getText());
        String fullPrompt = promptText + "\n\n" + text;

        // Provider+model override fixed into the payload at enqueue time; use it if present, else the
        // globally-active engine. Routes through the same LLMAbstractEngine cascade as every other
        // request type instead of a direct Gemini REST call.
        LLMAbstractEngine engine = payload.containsKey("llmProvider")
                ? rateLimiterService.getEngine(LlmProvider.valueOf(payload.get("llmProvider")))
                : rateLimiterService.getEngine();
        String model = payload.getOrDefault("llmModel", "");

        String result = engine.submitFrom(fullPrompt, model);
        log.debug("Translate OK: {} chars -> {} chars", text.length(), result.length());

        // Runs on the queue worker thread regardless of whether any browser tab is still watching —
        // unlike the SSE push below, this write-back doesn't depend on a subscriber being connected.
        String postId = payload.get(FB_POST_ID_PAYLOAD_KEY);
        if (postId != null) {
            facebookPostManager.saveTranslation(Long.valueOf(postId), result);
        }
        return Map.of("result", result);
    }

    /**
     * Runs on {@link #sseScheduler} every {@link #POLL_INTERVAL_MS}: pushes a result to any open SSE
     * subscription ({@link #streamSubscribers}) and clears {@code facebook_posts.translate_task_id} for
     * any FB-post-owned request ({@link #fbPostTaskOwners}) that finally failed — the success case is
     * already handled unconditionally inside {@link #runTranslate}. Deliberately one shared poller
     * rather than a thread per subscription/owner, since translate volume is low and this only ever
     * checks the in-memory {@link RateLimiterService#pollResult} cache, not the LLM itself.
     */
    private void sweepPendingRequests() {
        for (String id : streamSubscribers.keySet()) {
            rateLimiterService.pollResult(id).ifPresent(result -> {
                List<SseEmitter> emitters = streamSubscribers.remove(id);
                if (emitters == null) return;
                for (SseEmitter emitter : emitters) sendAndComplete(emitter, result);
            });
        }
        for (String id : fbPostTaskOwners.keySet()) {
            rateLimiterService.pollResult(id).ifPresent(result -> {
                Long postId = fbPostTaskOwners.remove(id);
                if (postId != null && !"DONE".equals(result.status())) {
                    facebookPostManager.clearTranslateTask(postId);
                }
            });
        }
    }
}

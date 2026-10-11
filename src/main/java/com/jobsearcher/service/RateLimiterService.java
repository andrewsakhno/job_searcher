package com.jobsearcher.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.manager.ExternalLlmRequestManager;
import com.jobsearcher.manager.LlmProcessingQueueManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.ExternalLlmOrigin;
import com.jobsearcher.model.LlmProcessingQueueEntry;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.service.llm.ExternalLlmContext;
import com.jobsearcher.service.llm.ExternalLlmDeferredException;
import com.jobsearcher.service.llm.LLMAbstractEngine;
import com.jobsearcher.service.llm.LlmProvider;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Serializes every outgoing user-triggered LLM request — CV-match scoring, CV generation,
 * translate, Gemini-key verification, and the KB-dialogue assistant (see {@link RequestType}) —
 * through one of two FIFO {@link Lane}s ({@link #laneFor}): every batch/background type shares
 * {@link #queueLane}, while {@link RequestType#KB_DIALOGUE} — a live back-and-forth with a
 * candidate waiting on each reply — gets its own {@link #interactiveLane}, so it never queues
 * behind a long batch backlog (e.g. scoring dozens of vacancies, each call taking a minute or
 * more). Each lane enforces its own minimum delay between consecutive calls, read fresh from
 * `js_properties` before each wait, so a change saved on `/llm-config` takes effect on the next
 * queued call without a restart; the actual outbound call still ultimately serializes per-model
 * on {@link LLMAbstractEngine}'s own lane, so having two request-side lanes here does not risk
 * exceeding the provider's real rate limit.
 *
 * <p>Every request type goes through the <em>persisted</em> path ({@link #enqueuePersisted}):
 * each is durably recorded in the {@code llm_processing_queue} table so pending requests aren't
 * silently dropped by a restart, and re-hydrated into its lane on startup (see
 * {@link #rehydrateOnStartup}). A row is only removed once the request finally finishes —
 * success, a non-quota failure, or after quota-backoff retries have exhausted. The eventual
 * result/error is kept in a short-lived in-memory cache for the originating HTTP request to poll
 * (that cache does not need to survive a restart: a browser tab that was waiting on it is gone
 * too). {@link #isPaused()}/{@link #setPaused} and {@link #clearQueue()} act queue-wide, across
 * both lanes and every request type — pausing (or clearing) processing for one kind of request
 * necessarily blocks the others too, since they share one active engine.
 *
 * <p><b>Retryable-failure backoff (persisted path):</b> every call made through
 * {@link #enqueuePersisted} is wrapped by {@link Lane#callWithQuotaBackoff}. On a retryable
 * failure — {@link #isRetryableGeminiError}: an HTTP 429 ("quota exceeded"), an HTTP 503 ("model
 * currently experiencing high demand"), or a connect/read timeout — the call is retried in place
 * after doubling the lane's effective inter-call interval, and this elevated interval also governs
 * the wait before every subsequent call on that lane until it recovers — which also means every
 * other item still queued behind it inherits an inflated ETA (see {@link Lane#getObservedAvgIntervalSecs}).
 * The doubling is capped at {@link #MAX_BACKOFF_SECS} (5 hours) for a 429/503 — a genuine
 * provider-side signal (real quota exhaustion or real overload) that can legitimately take that
 * long to clear — but at the much lower {@link #MAX_TIMEOUT_BACKOFF_SECS} for a connect/read
 * timeout, which is typically just a transient network blip and previously shared the same 5-hour
 * cap, letting one flaky connection balloon the whole lane's pacing (and every queued item's ETA)
 * for hours. Retries are not unbounded: once a call has been attempted {@link #getQuotaMaxAttempts}
 * times (initial call included, default {@link #DEFAULT_QUOTA_MAX_ATTEMPTS}) and still fails the
 * same way, the exception propagates instead of backing off again. Any other exception is not
 * retried.
 *
 * <p>The actual outbound call for every request type is made through
 * {@link com.jobsearcher.service.llm.LLMAbstractEngine#submit}, on whichever provider is
 * currently active ({@link #getEngine()} — Gemini or a locally-running Ollama instance), which
 * serializes it again on that engine's own lane and, on a retryable failure, steps down through
 * its configured models heaviest-to-lightest rather than failing the job outright — see that
 * class's Javadoc for the cascade/exhaustion semantics. {@link #isQuotaExhausted()}/
 * {@link #getQuotaExhaustedUntilMillis()} simply delegate to the active engine, since only
 * {@code LLMGeminiEngine} currently implements a real cooldown.
 */
@Service
public class RateLimiterService {

    private static final Logger log = LoggerFactory.getLogger(RateLimiterService.class);

    public static final String RATE_LIMIT_INTERVAL_SECS_KEY = "gemini_rate_limit_interval_secs";
    public static final long DEFAULT_INTERVAL_SECS = 60L;

    public static final String QUOTA_MAX_ATTEMPTS_KEY = "gemini_quota_max_attempts";
    public static final long DEFAULT_QUOTA_MAX_ATTEMPTS = 10L;

    /**
     * How long a finished result stays available for polling before being evicted. Was 10 minutes;
     * bumped as a safety margin after a real incident where the Chrome extension's LinkedIn Agent
     * (interactive lane) backed up under heavy multi-window traffic and a couple of drafts finished
     * without any poller catching them inside the old window, silently losing the result. The extension
     * now also self-heals from a lost/evicted result (see background.js's PENDING_DRAFT_MAX_AGE_MS), but
     * this is the more direct fix — give polling a realistically wide window in the first place.
     */
    private static final long RESULT_TTL_MS = 30 * 60 * 1000L;

    /** Ceiling for a 429/503 backoff: doubling never pushes a lane's effective interval past this. */
    private static final long MAX_BACKOFF_SECS = 5 * 3600L;

    /**
     * Ceiling for a connect/read-timeout backoff — much lower than {@link #MAX_BACKOFF_SECS}
     * because a timeout is typically a transient network blip, not a real provider-side signal, so
     * it doesn't warrant holding the whole lane (and every item queued behind it) to a multi-hour
     * pace the way a genuine 429/503 does.
     */
    private static final long MAX_TIMEOUT_BACKOFF_SECS = 10 * 60L;

    /** `js_properties` key holding which {@link LlmProvider} {@link #getEngine()} returns — switched from the dropdown on `/vacancies`. */
    public static final String ACTIVE_PROVIDER_KEY = "llm_active_provider";
    public static final LlmProvider DEFAULT_ACTIVE_PROVIDER = LlmProvider.GEMINI;

    public enum RequestType { CV_MATCH, CV_MATCH_MANUAL, VACANCY_DEVIATION, TRANSLATE, VERIFY_KEY, CV_GENERATE, COVER_LETTER_GENERATE, EMAIL_CLASSIFY, KB_DIALOGUE, KB_COMBINE, LINKEDIN_CHAT_REPLY, LINKEDIN_CHAT_REPLY_REPHRASE, LINKEDIN_CV_INTENT_CLASSIFY, BROWSER_AGENT_STEP, SUMMARIZE_FB_POST, LINKEDIN_CONTACT_SUMMARY, RELEVANCE_FB_POST, SKILL_EXTRACT }

    /**
     * Sentinel key a {@link RequestHandler} may put ({@code -> Boolean.TRUE}) in its returned map to
     * signal a third terminal outcome, "needs input" — a normal (non-exception) return that must be
     * recorded as {@link PersistedResult#needsInput} ({@code status "NEEDS_INPUT"}) rather than
     * {@code DONE}. Lets a handler ask for human input without changing the {@link RequestHandler}
     * interface (every other request type keeps working unchanged). Currently used only by
     * {@code CvGenerationService} for CV-generation clarification questions, which also carries the
     * questions under the {@code "clarifications"} key alongside this sentinel.
     */
    public static final String NEEDS_INPUT_SENTINEL_KEY = "__needsInput";

    @FunctionalInterface
    public interface RequestHandler {
        Map<String, Object> handle(Map<String, String> payload) throws Exception;
    }

    /**
     * A finished persisted-request outcome, polled via {@link #pollResult}. Three terminal statuses:
     * {@code "DONE"} (success, {@link #result} carries the handler's map), {@code "FAILED"}
     * ({@link #error} carries the message), and {@code "NEEDS_INPUT"} — a handler that returned
     * normally with the {@link #NEEDS_INPUT_SENTINEL_KEY} sentinel set, i.e. it needs human input
     * before it can finish (its {@link #result} map still carries whatever it returned, e.g. the
     * clarification questions). {@code NEEDS_INPUT} is a terminal poll outcome like the other two — the
     * queue row is removed either way (see {@link #runPersisted}); it is neither success nor failure.
     */
    public record PersistedResult(String status, Map<String, Object> result, String error) {
        public static PersistedResult done(Map<String, Object> result) { return new PersistedResult("DONE", result, null); }
        public static PersistedResult failed(String error) { return new PersistedResult("FAILED", null, error); }
        public static PersistedResult needsInput(Map<String, Object> result) { return new PersistedResult("NEEDS_INPUT", result, null); }
    }

    private record CachedResult(PersistedResult result, long completedAtMillis) {}

    /**
     * One currently-queued request, with its 0-indexed FIFO position across the <em>whole</em>
     * queue (every request type) and an ETA for that position — position times the lane's
     * in-memory EMA of the actually observed per-request interval, so it does factor in real
     * in-flight call latency (see {@link Lane#getObservedAvgIntervalSecs}). {@code model} is the
     * pinned {@code llmProvider}/{@code llmModel} from the request's own payload (see e.g.
     * {@link com.jobsearcher.service.CvMatchService#enqueue}) when that type has a per-request
     * model override configured, or {@code "<active provider> (auto)"} when it will run on
     * whichever model the active engine's cascade lands on at call time.
     */
    public record QueueItem(String id, RequestType type, String jobId, int position, long etaSeconds, String model) {}

    /**
     * Approximate remaining time for one request type: currently-queued count for that type times
     * its lane's in-memory EMA of the observed per-call interval ({@link Lane#getObservedAvgIntervalSecs})
     * — count * time-per-record. Simpler than {@link #queueSnapshot}'s per-item position-based ETA
     * (which also counts every OTHER type ahead of it on the same shared lane); this is a type-scoped
     * aggregate for a page-level "N queued, ~M remaining" status line rather than a per-item ETA — see
     * {@code FacebookGroupsController}'s queue-status endpoint.
     */
    public record QueueEta(int count, long etaSeconds) {}

    private final JsPropertyManager jsPropertyManager;
    private final LlmProcessingQueueManager queueManager;
    private final ExternalLlmPolicy externalLlmPolicy;
    private final ExternalLlmRequestManager externalRequestManager;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Map<RequestType, RequestHandler> handlers = new ConcurrentHashMap<>();
    private final Map<String, CachedResult> resultCache = new ConcurrentHashMap<>();
    private final Map<LlmProvider, LLMAbstractEngine> engines;
    private final AtomicBoolean paused = new AtomicBoolean(false);

    /** Carries every persisted request type except {@link RequestType#KB_DIALOGUE} ({@link #laneFor}). */
    private final Lane queueLane = new Lane("llm-processing-queue-worker");

    /** Carries {@link RequestType#KB_DIALOGUE} only — see {@link #laneFor}. */
    private final Lane interactiveLane = new Lane("llm-processing-interactive-worker");

    public RateLimiterService(JsPropertyManager jsPropertyManager, LlmProcessingQueueManager queueManager,
                               ExternalLlmPolicy externalLlmPolicy, ExternalLlmRequestManager externalRequestManager,
                               List<LLMAbstractEngine> llmEngines) {
        this.jsPropertyManager = jsPropertyManager;
        this.queueManager = queueManager;
        this.externalLlmPolicy = externalLlmPolicy;
        this.externalRequestManager = externalRequestManager;
        this.engines = new EnumMap<>(LlmProvider.class);
        llmEngines.forEach(engine -> engines.put(engine.getProviderId(), engine));
    }

    /**
     * The {@link LLMAbstractEngine} currently selected for every LLM request — persisted
     * `js_properties` key {@link #ACTIVE_PROVIDER_KEY}, switched from the dropdown on `/vacancies`.
     * Falls back to {@link #DEFAULT_ACTIVE_PROVIDER} if unset or unrecognized.
     */
    public LLMAbstractEngine getEngine() {
        return engines.get(getActiveProvider());
    }

    /** A specific engine regardless of which one is currently active — used by `/llm-config` to display/edit every provider's own settings. */
    public LLMAbstractEngine getEngine(LlmProvider provider) {
        return engines.get(provider);
    }

    public LlmProvider getActiveProvider() {
        return jsPropertyManager.findById(ACTIVE_PROVIDER_KEY)
                .map(JsProperty::getValue)
                .map(value -> {
                    try {
                        return LlmProvider.valueOf(value.trim());
                    } catch (IllegalArgumentException e) {
                        return DEFAULT_ACTIVE_PROVIDER;
                    }
                })
                .orElse(DEFAULT_ACTIVE_PROVIDER);
    }

    public void setActiveProvider(LlmProvider provider) {
        jsPropertyManager.save(new JsProperty(ACTIVE_PROVIDER_KEY, provider.name()));
    }

    /** Registers the executor for a given persisted request type. Must be called before any {@link #enqueuePersisted} for that type. */
    public void registerHandler(RequestType type, RequestHandler handler) {
        handlers.put(type, handler);
    }

    /**
     * Durably records a request of the given type/payload in {@code llm_processing_queue} (random
     * UUID id), then schedules it for FIFO execution on {@link #queueLane}. Returns the id the
     * caller polls via {@link #pollResult}.
     */
    public String enqueuePersisted(RequestType type, Map<String, String> payload) {
        return enqueuePersisted(type, UUID.randomUUID().toString(), payload);
    }

    /**
     * Same as {@link #enqueuePersisted(RequestType, Map)} but with a caller-chosen id — used by
     * CV-match, which keys its queue entries by jobId so a job can only be queued once
     * ({@link #isJobQueued}) and its position/ETA can be looked up by jobId instead of a request id.
     * Also used by {@code KnowledgeBankDialogueService}, which reuses the same id across every turn
     * of one entry's dialogue — so any cached result still sitting under that id from the entry's
     * previous, already-answered turn is evicted here, before the new turn is queued. Without this,
     * {@link #pollResult} could hand back that stale result (e.g. a {@code NEEDS_INPUT} question the
     * candidate already answered) to a poll issued while the new turn is still genuinely running,
     * making the dialogue look like it repeated a question it hadn't actually re-asked.
     */
    public String enqueuePersisted(RequestType type, String id, Map<String, String> payload) {
        resultCache.remove(id);
        // Diagnostic trail for "why is the LLM queue busy right now" — every caller is expected to set
        // "source" describing which application layer triggered this request and why (e.g. a Chrome
        // extension background watch, a webapp button, an automatic pipeline step). Falls back to
        // "unspecified" rather than failing so a caller that forgets to set it doesn't lose the request.
        log.info("LLM enqueue: type={} id={} jobId={} source={}", type, id, payload.get("jobId"),
                payload.getOrDefault("source", "unspecified"));
        try {
            queueManager.enqueue(id, type.name(), payload.get("jobId"), objectMapper.writeValueAsString(payload));
        } catch (Exception e) {
            throw new IllegalStateException("Failed to persist LLM processing queue entry", e);
        }
        laneFor(type).add(() -> runPersisted(id, type, payload));
        return id;
    }

    /**
     * {@link #queueLane} carries every background/batch request type (CV-match scoring, CV
     * generation, translation, etc). {@link #interactiveLane} is a second, independent FIFO reserved
     * for {@link RequestType#KB_DIALOGUE}, {@link RequestType#LINKEDIN_CHAT_REPLY} and
     * {@link RequestType#BROWSER_AGENT_STEP} — all a live back-and-forth with a candidate waiting on
     * each reply (the last one is a candidate watching an agent run step through a page one action at
     * a time), which must not queue behind a long batch backlog (e.g. scoring dozens of vacancies,
     * each call taking a minute or more) the way it did before this split existed. Both lanes
     * ultimately call the same {@link LLMAbstractEngine}, which paces actual outbound calls per model
     * on its own lane ({@code LLMAbstractEngine.Lane}) — so splitting the request-side FIFO here does
     * not risk exceeding the provider's real rate limit, it only decides which requests wait on which
     * other requests before reaching the engine.
     */
    private Lane laneFor(RequestType type) {
        return type == RequestType.KB_DIALOGUE || type == RequestType.LINKEDIN_CHAT_REPLY
                || type == RequestType.BROWSER_AGENT_STEP ? interactiveLane : queueLane;
    }

    /** {@code true} if a request of this type is already queued for this jobId (CV-match dedup — a job can only be queued once). */
    public boolean isJobQueued(String jobId, RequestType type) {
        return queueManager.existsQueuedJob(jobId, type.name());
    }

    /**
     * jobIds with a request of this type currently queued/running — lets a page-load render (e.g.
     * the vacancies table) restore an in-flight "generating…" button state that a client-side-only
     * flag would otherwise lose on reload, without a per-row status round-trip (see
     * {@link com.jobsearcher.web.VacanciesController}).
     */
    public java.util.Set<String> queuedJobIds(RequestType type) {
        java.util.Set<String> jobIds = new java.util.HashSet<>();
        for (LlmProcessingQueueEntry entry : queueManager.findAllOrdered()) {
            if (type.name().equals(entry.getRequestType()) && entry.getJobId() != null) {
                jobIds.add(entry.getJobId());
            }
        }
        return jobIds;
    }

    /** Removes a queued-but-not-yet-run request without running it (e.g. CV-match's "clear results" action). */
    public void removeQueued(String id) {
        queueManager.remove(id);
    }

    /** Result of a persisted request, if it has finished; empty while still queued/running. */
    public Optional<PersistedResult> pollResult(String id) {
        evictStaleResults();
        CachedResult cached = resultCache.get(id);
        return Optional.ofNullable(cached).map(CachedResult::result);
    }

    private void runPersisted(String id, RequestType type, Map<String, String> payload) {
        RequestHandler handler = handlers.get(type);
        Optional<ExternalLlmContext.Mode> externalMode = externalLlmPolicy.contextModeFor(type);
        try {
            if (handler == null) throw new IllegalStateException("No handler registered for " + type);
            // The handler runs on this thread (see Lane#callWithQuotaBackoff), so the thread-local context reaches the engine.
            externalMode.ifPresent(mode -> ExternalLlmContext.install(mode, List.of()));
            Map<String, Object> result = laneFor(type).callWithQuotaBackoff(() -> handler.handle(payload));
            // A handler may return normally yet signal "needs human input" via the sentinel key —
            // a third terminal outcome recorded as NEEDS_INPUT instead of DONE (queue row still removed).
            PersistedResult persisted = Boolean.TRUE.equals(result.get(NEEDS_INPUT_SENTINEL_KEY))
                    ? PersistedResult.needsInput(result)
                    : PersistedResult.done(result);
            resultCache.put(id, new CachedResult(persisted, System.currentTimeMillis()));
        } catch (ExternalLlmDeferredException deferred) {
            // Not cached: pollers keep seeing "still running" until an external model's result is applied.
            boolean forced = externalMode.filter(m -> m == ExternalLlmContext.Mode.DEFER_ALWAYS).isPresent();
            parkExternally(id, type, payload, deferred.getPrompt(),
                    forced ? ExternalLlmOrigin.FORCED_MODE : ExternalLlmOrigin.AUTO_FALLBACK);
        } catch (Exception e) {
            log.warn("Persisted LLM request {} ({}) failed: {}", id, type, responseBodyOrMessage(e));
            resultCache.put(id, new CachedResult(PersistedResult.failed(e.getMessage()), System.currentTimeMillis()));
        } finally {
            ExternalLlmContext.clear();
            queueManager.remove(id);
        }
    }

    /** Payload key carrying the original queue id, so an applied external result can be published under it for the original pollers. */
    public static final String QUEUE_ID_KEY = "__queueId";

    private void parkExternally(String id, RequestType type, Map<String, String> payload, String prompt, ExternalLlmOrigin origin) {
        String jobId = payload.get("jobId");
        if (jobId != null && externalRequestManager.existsActive(type.name(), jobId)) {
            log.info("External LLM queue: {} for jobId={} already waiting; not parking a duplicate (id={})", type, jobId, id);
            return;
        }
        try {
            Map<String, String> stored = new HashMap<>(payload);
            stored.put(QUEUE_ID_KEY, id);
            externalRequestManager.create(type.name(), jobId, objectMapper.writeValueAsString(stored),
                    ExternalLlmEnvelope.wrapPrompt(prompt), origin);
            log.info("External LLM queue: parked {} id={} jobId={} origin={}", type, id, jobId, origin);
        } catch (Exception e) {
            log.warn("External LLM queue: failed to park {} id={}: {}", type, id, e.getMessage());
            resultCache.put(id, new CachedResult(PersistedResult.failed("Could not park request for external model: " + e.getMessage()),
                    System.currentTimeMillis()));
        }
    }

    /**
     * Re-runs a registered handler directly (no lane pacing, no provider call) with {@code responses}
     * as the answers of its LLM calls, in call order. Throws {@link ExternalLlmDeferredException} when
     * the handler needs a further answer — the caller parks that as the next step.
     */
    public Map<String, Object> replay(RequestType type, Map<String, String> payload, List<String> responses) throws Exception {
        RequestHandler handler = handlers.get(type);
        if (handler == null) throw new IllegalStateException("No handler registered for " + type);
        ExternalLlmContext.install(ExternalLlmContext.Mode.REPLAY, responses);
        try {
            return handler.handle(payload);
        } finally {
            ExternalLlmContext.clear();
        }
    }

    /** Publishes the outcome of an applied external result under the original queue id, where the original pollers look. */
    public void publishExternalOutcome(String queueId, Map<String, Object> result) {
        PersistedResult persisted = Boolean.TRUE.equals(result.get(NEEDS_INPUT_SENTINEL_KEY))
                ? PersistedResult.needsInput(result)
                : PersistedResult.done(result);
        resultCache.put(queueId, new CachedResult(persisted, System.currentTimeMillis()));
    }

    /** Publishes a failure/refusal under the original queue id. */
    public void publishExternalFailure(String queueId, String error) {
        resultCache.put(queueId, new CachedResult(PersistedResult.failed(error), System.currentTimeMillis()));
    }

    private boolean isQuotaExceeded(Throwable e) {
        return e instanceof HttpStatusCodeException httpEx && httpEx.getStatusCode().value() == 429;
    }

    /** HTTP 503 ("model overloaded") — Gemini's transient-unavailability response, distinct from a 429 quota error. */
    private boolean isServiceUnavailable(Throwable e) {
        return e instanceof HttpStatusCodeException httpEx && httpEx.getStatusCode().value() == 503;
    }

    /** A connect/read timeout anywhere in the cause chain (RestTemplate wraps these in {@link org.springframework.web.client.ResourceAccessException}). */
    private boolean isTimeout(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.net.SocketTimeoutException) return true;
        }
        return false;
    }

    /**
     * Everything {@link Lane#callWithQuotaBackoff} retries in place instead of failing the call
     * outright: a 429 quota error, a 503 ("high demand, try again later"), or a connect/read
     * timeout — all of these are typically transient and clear up within seconds to minutes, unlike
     * a genuinely exhausted quota.
     */
    private boolean isRetryableGeminiError(Throwable e) {
        return isQuotaExceeded(e) || isServiceUnavailable(e) || isTimeout(e);
    }

    /**
     * Splits a "PROVIDER|MODEL" composite model-override string (see {@code LlmConfigController}'s
     * per-request-type model-override tabs on {@code /llm-config}) into {@code {providerName, model}}.
     * Uses {@code |} as the separator (not {@code :}) because Ollama model tags themselves contain a
     * colon (e.g. {@code llama3.1:8b}). Returns {@code {"", ""}} if {@code composite} is null/blank,
     * has no separator, or the provider half isn't a valid {@link LlmProvider} — callers treat that as
     * "no override, use the normal default".
     */
    public static String[] splitModelOverride(String composite) {
        if (composite == null || composite.isBlank() || !composite.contains("|")) return new String[]{"", ""};
        int idx = composite.indexOf('|');
        String provider = composite.substring(0, idx).trim();
        String model = composite.substring(idx + 1).trim();
        try {
            LlmProvider.valueOf(provider);
        } catch (IllegalArgumentException e) {
            return new String[]{"", ""};
        }
        return new String[]{provider, model};
    }

    /** The raw Gemini error body for an HTTP error response, or the exception message for anything else. Also used by {@link LLMAbstractEngine} subclasses for retry/exhaustion logging. */
    public static String responseBodyOrMessage(Throwable e) {
        return e instanceof HttpStatusCodeException httpEx ? httpEx.getResponseBodyAsString() : e.getMessage();
    }

    /** Current effective inter-call delay on {@link #queueLane}, in seconds, for display (e.g. on `/llm-config`). */
    public long getEffectiveIntervalSecs() {
        return queueLane.getEffectiveIntervalSecs();
    }

    private void evictStaleResults() {
        long now = System.currentTimeMillis();
        resultCache.entrySet().removeIf(e -> now - e.getValue().completedAtMillis() > RESULT_TTL_MS);
    }

    /**
     * Re-hydrates any requests still sitting in {@code llm_processing_queue} from a previous run
     * (i.e. the app was restarted before they were dequeued) back into {@link #queueLane}. Runs
     * after the full context is up so every controller/service has already registered its handler.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void rehydrateOnStartup() {
        for (LlmProcessingQueueEntry entry : queueManager.findAllOrdered()) {
            try {
                RequestType type = RequestType.valueOf(entry.getRequestType());
                Map<String, String> payload = objectMapper.readValue(entry.getPayload(), new TypeReference<HashMap<String, String>>() {});
                laneFor(type).add(() -> runPersisted(entry.getId(), type, payload));
            } catch (Exception e) {
                log.warn("Dropping unreadable llm_processing_queue row id={}: {}", entry.getId(), e.getMessage());
                queueManager.remove(entry.getId());
            }
        }
    }

    /** Number of LLM calls currently queued or in-flight, across both {@link #queueLane} and {@link #interactiveLane} (not yet completed). */
    public int getQueueSize() {
        return queueLane.size() + interactiveLane.size();
    }

    /** See {@link QueueEta}. */
    public QueueEta queueEtaForType(RequestType type) {
        int count = queuedJobIds(type).size();
        long intervalSecs = laneFor(type).getObservedAvgIntervalSecs();
        return new QueueEta(count, count * intervalSecs);
    }

    /**
     * Combined size + approximate remaining time across several request types that share one lane
     * (e.g. {@link RequestType#SUMMARIZE_FB_POST} + {@link RequestType#RELEVANCE_FB_POST}, both on
     * {@link #queueLane}) — a page-level "N queued, ~M remaining" status line for a feature backed by
     * more than one request type, without exposing the whole shared lane (every other request type
     * riding it too). Every type passed in must share the same lane ({@link #laneFor}) — the interval
     * basis is taken from the first type only, since a lane's observed-interval EMA is lane-wide, not
     * per-type.
     */
    public QueueEta queueEtaForTypes(RequestType... types) {
        int count = 0;
        for (RequestType type : types) {
            count += queuedJobIds(type).size();
        }
        long intervalSecs = laneFor(types[0]).getObservedAvgIntervalSecs();
        return new QueueEta(count, count * intervalSecs);
    }

    /**
     * Every currently-queued request across all types, oldest (next to run) first, each annotated
     * with its position and an ETA (position times its lane's in-memory EMA of the actually observed
     * per-request interval — see {@link Lane#getObservedAvgIntervalSecs}). Position/ETA are computed
     * per lane ({@link #laneFor}), not across the whole {@code llm_processing_queue} table, since a
     * {@link RequestType#KB_DIALOGUE} row ahead of a batch row in insertion order no longer blocks it.
     */
    public List<QueueItem> queueSnapshot() {
        List<LlmProcessingQueueEntry> ordered = queueManager.findAllOrdered();
        List<QueueItem> result = new ArrayList<>();
        int queuePos = 0;
        int interactivePos = 0;
        for (LlmProcessingQueueEntry entry : ordered) {
            RequestType type = RequestType.valueOf(entry.getRequestType());
            Lane lane = laneFor(type);
            int position = lane == interactiveLane ? interactivePos++ : queuePos++;
            long intervalSecs = lane.getObservedAvgIntervalSecs();
            result.add(new QueueItem(entry.getId(), type, entry.getJobId(), position, position * intervalSecs,
                    resolveQueuedModel(type, entry.getPayload())));
        }
        return result;
    }

    /**
     * {@code VERIFY_KEY} pins no model (it lists a Gemini key's available models, not a generation
     * call) — always {@code "—"}. Every other type pins {@code llmProvider}/{@code llmModel} in its
     * own enqueue payload only when a per-request-type override is configured (see e.g.
     * {@link com.jobsearcher.service.CvMatchService#enqueue}); absent that, the call falls back to
     * the active engine's own cascade at call time, so there is no single fixed model to report yet.
     */
    private String resolveQueuedModel(RequestType type, String payloadJson) {
        if (type == RequestType.VERIFY_KEY) return "—";
        try {
            Map<String, String> payload = objectMapper.readValue(payloadJson, new TypeReference<HashMap<String, String>>() {});
            String model = payload.get("llmModel");
            if (model != null && !model.isBlank()) {
                return payload.getOrDefault("llmProvider", "") + ": " + model;
            }
        } catch (Exception e) {
            log.warn("Could not parse payload for queue snapshot model column: {}", e.getMessage());
        }
        return getActiveProvider().name() + " (auto)";
    }

    /** Pauses/resumes the queue worker, across every request type. While paused, queued rows are left untouched — nothing is processed or removed. */
    public void setPaused(boolean value) {
        paused.set(value);
    }

    public boolean isPaused() {
        return paused.get();
    }

    /** Stops any further draining and wipes every pending row of every type (does not affect a computation already in flight). Also drops the lane's elevated quota-exceeded backoff, so the next call isn't stuck waiting out a stale multi-minute interval from before the clear. */
    public void clearQueue() {
        queueManager.clear();
        queueLane.resetBackoff();
        interactiveLane.resetBackoff();
    }

    /** Reads the configured inter-call delay in seconds from `js_properties`, defaulting to {@link #DEFAULT_INTERVAL_SECS}. */
    public long getIntervalSecs() {
        return jsPropertyManager.findById(RATE_LIMIT_INTERVAL_SECS_KEY)
                .map(JsProperty::getValue)
                .map(value -> {
                    try {
                        long parsed = Long.parseLong(value.trim());
                        return parsed > 0 ? parsed : DEFAULT_INTERVAL_SECS;
                    } catch (NumberFormatException e) {
                        return DEFAULT_INTERVAL_SECS;
                    }
                })
                .orElse(DEFAULT_INTERVAL_SECS);
    }

    /**
     * Reads the configured max quota-exceeded attempts (initial call plus retries) from
     * `js_properties`, defaulting to {@link #DEFAULT_QUOTA_MAX_ATTEMPTS}. Once a task's 429
     * retries hit this count, {@link Lane#callWithQuotaBackoff} gives up and lets the exception
     * propagate instead of backing off again.
     */
    public long getQuotaMaxAttempts() {
        return jsPropertyManager.findById(QUOTA_MAX_ATTEMPTS_KEY)
                .map(JsProperty::getValue)
                .map(value -> {
                    try {
                        long parsed = Long.parseLong(value.trim());
                        return parsed > 0 ? parsed : DEFAULT_QUOTA_MAX_ATTEMPTS;
                    } catch (NumberFormatException e) {
                        return DEFAULT_QUOTA_MAX_ATTEMPTS;
                    }
                })
                .orElse(DEFAULT_QUOTA_MAX_ATTEMPTS);
    }

    /**
     * {@code true} while the active engine is in a post-exhaustion cooldown (only
     * {@code LLMGeminiEngine} currently records one, on a genuine quota error surviving its full
     * heavy&rarr;light cascade). While {@code true}, new work should be refused (see e.g.
     * {@code CvMatchService.enqueue}) and already-queued rows are left untouched by the worker
     * loop too. The `/vacancies` page polls this (via `CvMatchController`) to show a red banner
     * with the remaining time.
     */
    public boolean isQuotaExhausted() {
        return getEngine().isQuotaExhausted();
    }

    /** Epoch millis until which {@link #isQuotaExhausted()} holds; 0 means "not applicable/never recorded". */
    public long getQuotaExhaustedUntilMillis() {
        return getEngine().getQuotaExhaustedUntilMillis();
    }

    @PreDestroy
    public void shutdown() {
        queueLane.shutdown();
        interactiveLane.shutdown();
    }

    /**
     * A single FIFO worker over its own queue, with its own rate-limit state
     * ({@code lastRunAt}/{@code effectiveIntervalSecs}), carrying every persisted request type.
     */
    private final class Lane {
        private final BlockingQueue<Runnable> queue = new LinkedBlockingQueue<>();
        private final ExecutorService worker;
        private volatile long lastRunAt = 0L;

        /** EMA (favours recent samples over a fixed window so the ETA reacts to a slowing/speeding provider) smoothing factor for {@link #avgObservedIntervalMs}. */
        private static final double EMA_ALPHA = 0.3;

        /** In-memory-only (never persisted, reset on restart) EMA, in ms, of the actually observed gap between consecutive call starts on this lane — captures the enforced rate-limit wait plus any overrun where the call itself ran longer. Written only by the single worker thread, so {@code volatile} suffices. */
        private volatile double avgObservedIntervalMs = 0.0;

        /**
         * Current effective inter-call interval for this lane, in seconds. 0 means "not yet
         * initialized"; once initialized it tracks {@link #getIntervalSecs} live as long as it's at
         * or below that configured value, and only decouples from it while elevated by this lane's
         * own quota-exceeded backoff.
         */
        private final AtomicLong effectiveIntervalSecs = new AtomicLong(0L);

        Lane(String threadName) {
            this.worker = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, threadName);
                t.setDaemon(true);
                return t;
            });
            worker.submit(this::processLoop);
        }

        void add(Runnable task) {
            queue.add(task);
        }

        int size() {
            return queue.size();
        }

        /**
         * Runs {@code task}, waiting out this lane's current inter-call interval first (same
         * spacing enforced between any two tasks queued on this lane — see {@link #lastRunAt}), and
         * retrying in place on a retryable Gemini failure — {@link #isRetryableGeminiError}: a
         * "quota exceeded" (HTTP 429) response, a 503 ("high demand, try again later"), or a
         * connect/read timeout: doubles {@link #effectiveIntervalSecs} (capped at
         * {@link #MAX_BACKOFF_SECS}) and waits out the new, longer interval before trying again.
         * Retries up to {@link #getQuotaMaxAttempts} total attempts (initial call included, re-read
         * fresh on every attempt so a change saved mid-retry takes effect immediately); once that
         * count is reached the exception propagates instead of backing off again, so a task that
         * never recovers eventually fails and is dropped by the caller rather than retrying forever.
         * Any other exception is not retried and propagates immediately. On success,
         * {@link #onGeminiCallSucceeded} walks the effective interval back down. Because every
         * attempt (initial or retry) waits via the same {@link #waitForNextSlot}, {@link #lastRunAt}
         * always reflects the most recent actual call on this lane — including ones made mid-retry,
         * deep into a backoff — so the next queued task on this lane is correctly spaced from that,
         * not from when this task was first dequeued.
         */
        <T> T callWithQuotaBackoff(Callable<T> task) throws Exception {
            int attempt = 1;
            while (true) {
                waitForNextSlot();
                try {
                    T result = task.call();
                    onGeminiCallSucceeded();
                    return result;
                } catch (Exception e) {
                    if (!isRetryableGeminiError(e)) throw e;
                    long maxAttempts = getQuotaMaxAttempts();
                    if (attempt >= maxAttempts) {
                        log.warn("LLM call failed on attempt {}/{}; giving up. Response: {}",
                                attempt, maxAttempts, responseBodyOrMessage(e));
                        throw e;
                    }
                    long waitSecs = onQuotaExceeded(isTimeout(e));
                    log.warn("LLM call failed (attempt {}/{}); backing off {}s before retry. Response: {}",
                            attempt, maxAttempts, waitSecs, responseBodyOrMessage(e));
                    attempt++;
                }
            }
        }

        private void waitForNextSlot() throws InterruptedException {
            long intervalMs = currentIntervalSecs() * 1000L;
            long waitMs = intervalMs - (System.currentTimeMillis() - lastRunAt);
            if (waitMs > 0) {
                Thread.sleep(waitMs);
            }
            long now = System.currentTimeMillis();
            // Skip the very first call ever (lane never ran): its "gap" from lastRunAt==0 would be a
            // bogus ~epoch-sized delta that would poison the EMA — just seed lastRunAt.
            if (lastRunAt != 0L) {
                long observedGapMs = now - lastRunAt;
                avgObservedIntervalMs = avgObservedIntervalMs <= 0
                        ? observedGapMs
                        : (EMA_ALPHA * observedGapMs + (1 - EMA_ALPHA) * avgObservedIntervalMs);
            }
            lastRunAt = now;
        }

        /** Observed avg per-call interval (the in-memory {@link #avgObservedIntervalMs} EMA) rounded to whole seconds, falling back to the configured {@link #currentIntervalSecs} until at least one gap has been sampled. */
        long getObservedAvgIntervalSecs() {
            double avg = avgObservedIntervalMs;
            return avg > 0 ? Math.round(avg / 1000.0) : currentIntervalSecs();
        }

        /**
         * Doubles this lane's effective interval and returns the new value — capped at
         * {@link #MAX_TIMEOUT_BACKOFF_SECS} for a connect/read timeout, or at {@link #MAX_BACKOFF_SECS}
         * for a real 429/503. Applying the lower cap re-clamps the interval down immediately even if a
         * prior 429/503 on this same lane had already pushed it above the timeout ceiling — a plain
         * network blip shouldn't keep riding out a stale multi-hour quota backoff either.
         */
        private long onQuotaExceeded(boolean isTimeout) {
            long cap = isTimeout ? MAX_TIMEOUT_BACKOFF_SECS : MAX_BACKOFF_SECS;
            long doubled = Math.min(currentIntervalSecs() * 2, cap);
            effectiveIntervalSecs.set(doubled);
            return doubled;
        }

        /** Shrinks this lane's effective interval by 1.5x toward the configured base, one successful call at a time. */
        private void onGeminiCallSucceeded() {
            long configured = getIntervalSecs();
            long current = effectiveIntervalSecs.get();
            if (current > configured) {
                effectiveIntervalSecs.set(Math.max((long) (current / 1.5), configured));
            }
        }

        /**
         * The interval actually used for this lane's next wait: tracks {@link #getIntervalSecs}
         * live while at or below it, and stays elevated above it only while this lane's own
         * quota-exceeded backoff is in effect.
         */
        private long currentIntervalSecs() {
            long configured = getIntervalSecs();
            long current = effectiveIntervalSecs.get();
            if (current < configured) {
                effectiveIntervalSecs.set(configured);
                return configured;
            }
            return current;
        }

        long getEffectiveIntervalSecs() {
            return currentIntervalSecs();
        }

        /** Drops any elevated quota-exceeded backoff back to "uninitialized", so the next call re-reads the configured base interval instead of waiting out a stale elevated one. */
        void resetBackoff() {
            effectiveIntervalSecs.set(0L);
        }

        private void processLoop() {
            while (true) {
                try {
                    while (paused.get()) {
                        Thread.sleep(500);
                    }
                    Runnable task = queue.take();
                    task.run();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (Exception e) {
                    log.warn("LLM processing queue task failed unexpectedly: {}", e.getMessage());
                }
            }
        }

        void shutdown() {
            worker.shutdownNow();
        }
    }
}

package com.jobsearcher.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.manager.GeminiRequestQueueManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.GeminiRequestQueueEntry;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.service.llm.LLMAbstractEngine;
import com.jobsearcher.service.llm.LlmProvider;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;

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
import java.util.concurrent.atomic.AtomicLong;

/**
 * Serializes outgoing Gemini translate/verify-key calls through a single FIFO {@link Lane}
 * ({@link #configLane}), enforcing a minimum delay between consecutive calls so the app never
 * exceeds Gemini's per-minute rate limit regardless of how many requests arrive concurrently. The
 * delay is read fresh from `js_properties` before each wait, so a change saved on `/llm-config`
 * takes effect on the next queued call without a restart.
 *
 * <p>Translate and verify-key requests go through the <em>persisted</em> path
 * ({@link #enqueuePersisted}): each is durably recorded in the {@code gemini_request_queue}
 * table so pending requests aren't silently dropped by a restart, and re-hydrated into
 * {@link #configLane} on startup (see {@link #rehydrateOnStartup}). A row is only removed once the
 * request finally finishes — success, a non-quota failure, or after quota-backoff retries have
 * exhausted. The eventual result/error is kept in a short-lived in-memory cache for the originating
 * HTTP request to poll (that cache does not need to survive a restart: a browser tab that was
 * waiting on it is gone too).
 *
 * <p><b>Retryable-failure backoff (persisted path):</b> every Gemini call made through
 * {@link #enqueuePersisted} is wrapped by {@link Lane#callWithQuotaBackoff}. On a retryable failure
 * — {@link Lane#isRetryableGeminiError}: an HTTP 429 ("quota exceeded"), an HTTP 503 ("model
 * currently experiencing high demand"), or a connect/read timeout — the call is retried in place
 * after doubling {@link #configLane}'s effective inter-call interval (capped at
 * {@link #MAX_BACKOFF_SECS}, 5 hours), and this elevated interval also governs the wait before
 * every subsequent call on that lane until it recovers. Retries are not unbounded: once a call has
 * been attempted {@link #getQuotaMaxAttempts} times (initial call included, default
 * {@link #DEFAULT_QUOTA_MAX_ATTEMPTS}) and still fails the same way, the exception propagates
 * instead of backing off again. Any other exception is not retried.
 *
 * <p><b>CV-match scoring</b> no longer runs through this class's lane at all — each provider is its
 * own {@link LLMAbstractEngine} (see {@code com.jobsearcher.service.llm}), with its own lane, rate
 * settings, and heavy&rarr;light model cascade tailored to that provider (a real Gemini quota vs. a
 * locally-running Ollama instance behave very differently on failure). {@link #getEngine()} is a
 * factory method that returns whichever engine is active — persisted `js_properties` key
 * {@code llm_active_provider}, switched from the dropdown on `/vacancies` — and
 * {@link com.jobsearcher.service.CvMatchService} calls {@link LLMAbstractEngine#submit} on it
 * directly. {@link #isQuotaExhausted()}/{@link #getQuotaExhaustedUntilMillis()} simply delegate to
 * the active engine, since only {@code LLMGeminiEngine} currently implements a real cooldown.
 */
@Service
public class RateLimiterService {

    private static final Logger log = LoggerFactory.getLogger(RateLimiterService.class);

    public static final String RATE_LIMIT_INTERVAL_SECS_KEY = "gemini_rate_limit_interval_secs";
    public static final long DEFAULT_INTERVAL_SECS = 60L;

    public static final String QUOTA_MAX_ATTEMPTS_KEY = "gemini_quota_max_attempts";
    public static final long DEFAULT_QUOTA_MAX_ATTEMPTS = 10L;

    /** How long a finished result stays available for polling before being evicted. */
    private static final long RESULT_TTL_MS = 10 * 60 * 1000L;

    /** Ceiling for the quota-exceeded backoff: doubling never pushes a lane's effective interval past this. */
    private static final long MAX_BACKOFF_SECS = 5 * 3600L;

    /** `js_properties` key holding which {@link LlmProvider} {@link #getEngine()} returns — switched from the dropdown on `/vacancies`. */
    public static final String ACTIVE_PROVIDER_KEY = "llm_active_provider";
    public static final LlmProvider DEFAULT_ACTIVE_PROVIDER = LlmProvider.GEMINI;

    public enum RequestType { TRANSLATE, VERIFY_KEY }

    @FunctionalInterface
    public interface RequestHandler {
        Map<String, Object> handle(Map<String, String> payload) throws Exception;
    }

    public record PersistedResult(String status, Map<String, Object> result, String error) {
        public static PersistedResult done(Map<String, Object> result) { return new PersistedResult("DONE", result, null); }
        public static PersistedResult failed(String error) { return new PersistedResult("FAILED", null, error); }
    }

    private record CachedResult(PersistedResult result, long completedAtMillis) {}

    private final JsPropertyManager jsPropertyManager;
    private final GeminiRequestQueueManager requestQueueManager;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Map<RequestType, RequestHandler> handlers = new ConcurrentHashMap<>();
    private final Map<String, CachedResult> resultCache = new ConcurrentHashMap<>();
    private final Map<LlmProvider, LLMAbstractEngine> engines;

    /** Carries translate and verify-key calls ({@link #enqueuePersisted}). */
    private final Lane configLane = new Lane("gemini-rate-limiter-config");

    public RateLimiterService(JsPropertyManager jsPropertyManager, GeminiRequestQueueManager requestQueueManager,
                               List<LLMAbstractEngine> llmEngines) {
        this.jsPropertyManager = jsPropertyManager;
        this.requestQueueManager = requestQueueManager;
        this.engines = new EnumMap<>(LlmProvider.class);
        llmEngines.forEach(engine -> engines.put(engine.getProviderId(), engine));
    }

    /**
     * The {@link LLMAbstractEngine} currently selected for CV-match scoring — persisted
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
     * Durably records a request of the given type/payload in {@code gemini_request_queue}, then
     * schedules it for FIFO execution on {@link #configLane}. Returns an id the caller polls via
     * {@link #pollResult}.
     */
    public String enqueuePersisted(RequestType type, Map<String, String> payload) {
        String id = UUID.randomUUID().toString();
        try {
            requestQueueManager.enqueue(id, type.name(), objectMapper.writeValueAsString(payload));
        } catch (Exception e) {
            throw new IllegalStateException("Failed to persist Gemini request queue entry", e);
        }
        configLane.add(() -> runPersisted(id, type, payload));
        return id;
    }

    /** Result of a persisted request, if it has finished; empty while still queued/running. */
    public Optional<PersistedResult> pollResult(String id) {
        evictStaleResults();
        CachedResult cached = resultCache.get(id);
        return Optional.ofNullable(cached).map(CachedResult::result);
    }

    private void runPersisted(String id, RequestType type, Map<String, String> payload) {
        RequestHandler handler = handlers.get(type);
        try {
            if (handler == null) throw new IllegalStateException("No handler registered for " + type);
            Map<String, Object> result = configLane.callWithQuotaBackoff(() -> handler.handle(payload));
            resultCache.put(id, new CachedResult(PersistedResult.done(result), System.currentTimeMillis()));
        } catch (Exception e) {
            log.warn("Persisted Gemini request {} ({}) failed: {}", id, type, responseBodyOrMessage(e));
            resultCache.put(id, new CachedResult(PersistedResult.failed(e.getMessage()), System.currentTimeMillis()));
        } finally {
            requestQueueManager.remove(id);
        }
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

    /** The raw Gemini error body for an HTTP error response, or the exception message for anything else. Also used by {@link LLMAbstractEngine} subclasses for retry/exhaustion logging. */
    public static String responseBodyOrMessage(Throwable e) {
        return e instanceof HttpStatusCodeException httpEx ? httpEx.getResponseBodyAsString() : e.getMessage();
    }

    /** Current effective inter-call delay on {@link #configLane}, in seconds, for display (e.g. on `/llm-config`). */
    public long getEffectiveIntervalSecs() {
        return configLane.getEffectiveIntervalSecs();
    }

    private void evictStaleResults() {
        long now = System.currentTimeMillis();
        resultCache.entrySet().removeIf(e -> now - e.getValue().completedAtMillis() > RESULT_TTL_MS);
    }

    /**
     * Re-hydrates any requests still sitting in {@code gemini_request_queue} from a previous run
     * (i.e. the app was restarted before they were dequeued) back into {@link #configLane}. Runs
     * after the full context is up so every controller has already registered its handler.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void rehydrateOnStartup() {
        for (GeminiRequestQueueEntry entry : requestQueueManager.findAllOrdered()) {
            try {
                RequestType type = RequestType.valueOf(entry.getRequestType());
                Map<String, String> payload = objectMapper.readValue(entry.getPayload(), new TypeReference<HashMap<String, String>>() {});
                configLane.add(() -> runPersisted(entry.getId(), type, payload));
            } catch (Exception e) {
                log.warn("Dropping unreadable gemini_request_queue row id={}: {}", entry.getId(), e.getMessage());
                requestQueueManager.remove(entry.getId());
            }
        }
    }

    /** Number of Gemini calls currently queued or in-flight on {@link #configLane} (not yet completed). */
    public int getQueueSize() {
        return configLane.size();
    }

    /** Reads the configured inter-call delay in seconds from `js_properties`, defaulting to {@link #DEFAULT_INTERVAL_SECS}. Shared base for both lanes. */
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
     * `js_properties`, defaulting to {@link #DEFAULT_QUOTA_MAX_ATTEMPTS}. Shared by both lanes —
     * once a task's 429 retries hit this count, {@link Lane#callWithQuotaBackoff} gives up and
     * lets the exception propagate instead of backing off again.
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
     * heavy&rarr;light cascade). While {@code true}, {@code CvMatchService.enqueue} refuses new work
     * and its worker leaves already-queued rows untouched. The `/vacancies` page polls this (via
     * `CvMatchController`) to show a red banner with the remaining time.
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
        configLane.shutdown();
    }

    /**
     * A single FIFO worker over its own queue, with its own rate-limit state
     * ({@code lastRunAt}/{@code effectiveIntervalSecs}), carrying only translate/verify-key calls.
     * CV-match's own lane now lives in each {@code LLMAbstractEngine} instead (see that class).
     */
    private final class Lane {
        private final BlockingQueue<Runnable> queue = new LinkedBlockingQueue<>();
        private final ExecutorService worker;
        private volatile long lastRunAt = 0L;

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
         * always reflects the most recent actual Gemini call on this lane — including ones made
         * mid-retry, deep into a backoff — so the next queued task on this lane is correctly spaced
         * from that, not from when this task was first dequeued.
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
                        log.warn("Gemini call failed on attempt {}/{}; giving up. Response: {}",
                                attempt, maxAttempts, responseBodyOrMessage(e));
                        throw e;
                    }
                    long waitSecs = onQuotaExceeded();
                    log.warn("Gemini call failed (attempt {}/{}); backing off {}s before retry. Response: {}",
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
            lastRunAt = System.currentTimeMillis();
        }

        /** Doubles this lane's effective interval (capped at {@link #MAX_BACKOFF_SECS}) and returns the new value. */
        private long onQuotaExceeded() {
            long doubled = Math.min(currentIntervalSecs() * 2, MAX_BACKOFF_SECS);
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

        private void processLoop() {
            while (true) {
                try {
                    Runnable task = queue.take();
                    task.run();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (Exception e) {
                    log.warn("Gemini rate-limited task failed unexpectedly: {}", e.getMessage());
                }
            }
        }

        void shutdown() {
            worker.shutdownNow();
        }
    }
}

package com.jobsearcher.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.manager.GeminiRequestQueueManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.GeminiRequestQueueEntry;
import com.jobsearcher.model.JsProperty;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Serializes every outgoing Gemini API call (translation, model-listing, and CV-match scoring)
 * through a single FIFO worker, enforcing a minimum delay between consecutive calls so the app
 * never exceeds Gemini's per-minute rate limit regardless of how many requests arrive
 * concurrently. The delay is read fresh from `js_properties` before each wait, so a change saved
 * on the Gemini config page takes effect on the next queued call without a restart.
 *
 * <p>Translate and verify-key requests go through the <em>persisted</em> path
 * ({@link #enqueuePersisted}): each is durably recorded in the {@code gemini_request_queue}
 * table so pending requests aren't silently dropped by a restart, and re-hydrated into the
 * in-memory queue on startup (see {@link #rehydrateOnStartup}). A row is only removed once the
 * request finally finishes — success, a non-quota failure, or (see below) after quota-backoff
 * retries have exhausted — mirroring {@code cv_match_queue}'s own remove-in-a-finally-block
 * lifecycle, so a request stuck retrying through a long quota backoff is still recovered if the
 * app restarts mid-retry. The eventual result/error is kept in a short-lived in-memory cache for
 * the originating HTTP request to poll (that cache does not need to survive a restart: a browser
 * tab that was waiting on it is gone too). CV-match scoring keeps using the older ephemeral
 * {@link #submit(Callable)} path directly, since it already has its own durable queue one layer
 * up ({@code cv_match_queue} / {@link CvMatchService}) that survives restarts on its own.
 *
 * <p><b>Quota-exceeded backoff:</b> every Gemini call made through either {@link #submit} or
 * {@link #enqueuePersisted} is wrapped by {@link #callWithQuotaBackoff}. On an HTTP 429 (Gemini's
 * "quota exceeded" response), the call is retried in place — not abandoned, not handed to the
 * next queued item — after doubling the effective inter-call interval (capped at
 * {@link #MAX_BACKOFF_SECS}, 5 hours), and this elevated interval also governs the wait before
 * every subsequent queued call until it recovers. On a call that finally succeeds, the effective
 * interval is halved (repeatedly, one success at a time) back down toward the configured base,
 * floored at that base. This effective interval is in-memory only ({@link #effectiveIntervalSecs})
 * and is <em>not</em> persisted — a restart always comes back up at the configured base, per
 * {@link #getIntervalSecs}. {@link #getEffectiveIntervalSecs} exposes the live value for display
 * on the `/gemini-config` page.
 */
@Service
public class RateLimiterService {

    private static final Logger log = LoggerFactory.getLogger(RateLimiterService.class);

    public static final String RATE_LIMIT_INTERVAL_SECS_KEY = "gemini_rate_limit_interval_secs";
    public static final long DEFAULT_INTERVAL_SECS = 60L;

    /** How long a finished result stays available for polling before being evicted. */
    private static final long RESULT_TTL_MS = 10 * 60 * 1000L;

    /** Ceiling for the quota-exceeded backoff: doubling never pushes the effective interval past this. */
    private static final long MAX_BACKOFF_SECS = 5 * 3600L;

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
    private final BlockingQueue<Runnable> queue = new LinkedBlockingQueue<>();
    private final Map<RequestType, RequestHandler> handlers = new ConcurrentHashMap<>();
    private final Map<String, CachedResult> resultCache = new ConcurrentHashMap<>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "gemini-rate-limiter");
        t.setDaemon(true);
        return t;
    });

    private volatile long lastRunAt = 0L;

    /**
     * Current effective inter-call interval, in seconds. 0 means "not yet initialized"; once
     * initialized it tracks {@link #getIntervalSecs} live as long as it's at or below that
     * configured value, and only decouples from it while elevated by quota-exceeded backoff.
     */
    private final AtomicLong effectiveIntervalSecs = new AtomicLong(0L);

    public RateLimiterService(JsPropertyManager jsPropertyManager, GeminiRequestQueueManager requestQueueManager) {
        this.jsPropertyManager = jsPropertyManager;
        this.requestQueueManager = requestQueueManager;
        worker.submit(this::processLoop);
    }

    /**
     * Enqueues a Gemini call for FIFO execution and returns a future completed once the
     * task has actually run (after waiting out any remaining rate-limit interval). Used by
     * CV-match, which already durably tracks its own pending work in {@code cv_match_queue}.
     */
    public <T> CompletableFuture<T> submit(Callable<T> task) {
        CompletableFuture<T> future = new CompletableFuture<>();
        queue.add(() -> {
            try {
                future.complete(callWithQuotaBackoff(task));
            } catch (Exception e) {
                future.completeExceptionally(e);
            }
        });
        return future;
    }

    /** Registers the executor for a given persisted request type. Must be called before any {@link #enqueuePersisted} for that type. */
    public void registerHandler(RequestType type, RequestHandler handler) {
        handlers.put(type, handler);
    }

    /**
     * Durably records a request of the given type/payload in {@code gemini_request_queue}, then
     * schedules it for FIFO execution. Returns an id the caller polls via {@link #pollResult}.
     */
    public String enqueuePersisted(RequestType type, Map<String, String> payload) {
        String id = UUID.randomUUID().toString();
        try {
            requestQueueManager.enqueue(id, type.name(), objectMapper.writeValueAsString(payload));
        } catch (Exception e) {
            throw new IllegalStateException("Failed to persist Gemini request queue entry", e);
        }
        queue.add(() -> runPersisted(id, type, payload));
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
            Map<String, Object> result = callWithQuotaBackoff(() -> handler.handle(payload));
            resultCache.put(id, new CachedResult(PersistedResult.done(result), System.currentTimeMillis()));
        } catch (Exception e) {
            log.warn("Persisted Gemini request {} ({}) failed: {}", id, type, e.getMessage());
            resultCache.put(id, new CachedResult(PersistedResult.failed(e.getMessage()), System.currentTimeMillis()));
        } finally {
            requestQueueManager.remove(id);
        }
    }

    /**
     * Runs {@code task}, waiting out the current inter-call interval first (same spacing enforced
     * between any two queued tasks — see {@link #lastRunAt}), and retrying in place on a Gemini
     * "quota exceeded" (HTTP 429) response: doubles {@link #effectiveIntervalSecs} (capped at
     * {@link #MAX_BACKOFF_SECS}) and waits out the new, longer interval before trying again —
     * indefinitely, since quota exhaustion is expected to eventually clear (e.g. a daily reset).
     * Any other exception is not retried and propagates immediately. On success,
     * {@link #onGeminiCallSucceeded} walks the effective interval back down. Because every
     * attempt (initial or retry) waits via the same {@link #waitForNextSlot}, {@link #lastRunAt}
     * always reflects the most recent actual Gemini call — including ones made mid-retry, hours
     * into a backoff — so the next queued task is correctly spaced from that, not from when this
     * task was first dequeued.
     */
    private <T> T callWithQuotaBackoff(Callable<T> task) throws Exception {
        while (true) {
            waitForNextSlot();
            try {
                T result = task.call();
                onGeminiCallSucceeded();
                return result;
            } catch (Exception e) {
                if (!isQuotaExceeded(e)) throw e;
                long waitSecs = onQuotaExceeded();
                log.warn("Gemini quota exceeded; backing off {}s before retry", waitSecs);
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

    private boolean isQuotaExceeded(Throwable e) {
        return e instanceof HttpStatusCodeException httpEx && httpEx.getStatusCode().value() == 429;
    }

    /** Doubles the effective interval (capped at {@link #MAX_BACKOFF_SECS}) and returns the new value. */
    private long onQuotaExceeded() {
        long doubled = Math.min(currentIntervalSecs() * 2, MAX_BACKOFF_SECS);
        effectiveIntervalSecs.set(doubled);
        return doubled;
    }

    /** Halves the effective interval toward the configured base, one successful call at a time. */
    private void onGeminiCallSucceeded() {
        long configured = getIntervalSecs();
        long current = effectiveIntervalSecs.get();
        if (current > configured) {
            effectiveIntervalSecs.set(Math.max(current / 2, configured));
        }
    }

    /**
     * The interval actually used for the next wait: tracks {@link #getIntervalSecs} live while at
     * or below it, and stays elevated above it only while quota-exceeded backoff is in effect.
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

    /** Current effective inter-call delay, in seconds, for display (e.g. on `/gemini-config`). */
    public long getEffectiveIntervalSecs() {
        return currentIntervalSecs();
    }

    private void evictStaleResults() {
        long now = System.currentTimeMillis();
        resultCache.entrySet().removeIf(e -> now - e.getValue().completedAtMillis() > RESULT_TTL_MS);
    }

    /**
     * Re-hydrates any requests still sitting in {@code gemini_request_queue} from a previous run
     * (i.e. the app was restarted before they were dequeued) back into the in-memory FIFO. Runs
     * after the full context is up so every controller has already registered its handler.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void rehydrateOnStartup() {
        for (GeminiRequestQueueEntry entry : requestQueueManager.findAllOrdered()) {
            try {
                RequestType type = RequestType.valueOf(entry.getRequestType());
                Map<String, String> payload = objectMapper.readValue(entry.getPayload(), new TypeReference<HashMap<String, String>>() {});
                queue.add(() -> runPersisted(entry.getId(), type, payload));
            } catch (Exception e) {
                log.warn("Dropping unreadable gemini_request_queue row id={}: {}", entry.getId(), e.getMessage());
                requestQueueManager.remove(entry.getId());
            }
        }
    }

    /** Number of Gemini calls currently queued or in-flight (not yet completed). */
    public int getQueueSize() {
        return queue.size();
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

    @PreDestroy
    public void shutdown() {
        worker.shutdownNow();
    }
}

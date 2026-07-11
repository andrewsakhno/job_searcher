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

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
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
 * Serializes outgoing Gemini API calls through two independent FIFO {@link Lane}s, each enforcing
 * its own minimum delay between consecutive calls so the app never exceeds Gemini's per-minute
 * rate limit regardless of how many requests arrive concurrently. The delay is read fresh from
 * `js_properties` before each wait, so a change saved on the Gemini config page takes effect on
 * the next queued call in either lane without a restart.
 *
 * <p>The two lanes exist so that one lane's Gemini call stuck retrying through a long
 * quota-exceeded backoff (see below) never blocks the other: {@link #cvMatchLane} carries only
 * CV-match scoring (via {@link #submit}), while {@link #configLane} carries translate and
 * verify-key requests (via {@link #enqueuePersisted}) — the interactive calls made from the
 * `/gemini-config` page, which a stuck CV-match backlog should not stall for hours. Each lane
 * tracks its own {@code lastRunAt} and effective interval independently; both still read the same
 * configured base interval from `js_properties`, so a single 429 on one lane doesn't imply the
 * other is actually safe from the same underlying quota — just that it isn't artificially blocked
 * behind the other's retry loop.
 *
 * <p>Translate and verify-key requests go through the <em>persisted</em> path
 * ({@link #enqueuePersisted}): each is durably recorded in the {@code gemini_request_queue}
 * table so pending requests aren't silently dropped by a restart, and re-hydrated into
 * {@link #configLane} on startup (see {@link #rehydrateOnStartup}). A row is only removed once the
 * request finally finishes — success, a non-quota failure, or (see below) after quota-backoff
 * retries have exhausted — mirroring {@code cv_match_queue}'s own remove-in-a-finally-block
 * lifecycle, so a request stuck retrying through a long quota backoff is still recovered if the
 * app restarts mid-retry. The eventual result/error is kept in a short-lived in-memory cache for
 * the originating HTTP request to poll (that cache does not need to survive a restart: a browser
 * tab that was waiting on it is gone too). CV-match scoring keeps using the older ephemeral
 * {@link #submit(List, ModelAwareTask)} path directly, since it already has its own durable queue
 * one layer up ({@code cv_match_queue} / {@link CvMatchService}) that survives restarts on its own.
 *
 * <p><b>Retryable-failure backoff (persisted path):</b> every Gemini call made through
 * {@link #enqueuePersisted} is wrapped by {@link Lane#callWithQuotaBackoff}. On a retryable failure
 * — {@link Lane#isRetryableGeminiError}: an HTTP 429 ("quota exceeded"), an HTTP 503 ("model
 * currently experiencing high demand"), or a connect/read timeout — the call is retried in place —
 * not abandoned, not handed to the next item queued on {@link #configLane} — after doubling that
 * lane's effective inter-call interval (capped at {@link #MAX_BACKOFF_SECS}, 5 hours), and this
 * elevated interval also governs the wait before every subsequent call on that lane until it
 * recovers. Retries are not unbounded: once a call has been attempted
 * {@link #getQuotaMaxAttempts} times (initial call included, default
 * {@link #DEFAULT_QUOTA_MAX_ATTEMPTS}) and still fails the same way, the exception propagates
 * instead of backing off again — the request is marked FAILED rather than retrying forever against
 * a quota (or an outage) that may never recover. Any other exception is not retried.
 *
 * <p><b>Retryable-failure backoff + heavy→light cascade (CV-match path):</b>
 * {@link #submit(List, ModelAwareTask)} is wrapped by {@link Lane#callWithQuotaBackoffCascade}
 * instead: CV-match is configured with an ordered list of models, heaviest first (`js_properties`
 * key {@code gemini_models}, order set by check order on `/gemini-config`), and
 * {@link #getQuotaMaxAttempts} bounds attempts <em>per model</em> rather than the whole task — once
 * the current model hits that limit on the same retryable-failure set as above, the call steps down
 * to the next (lighter) model (a fresh quota/availability bucket, so the backoff interval resets to
 * the configured base) and keeps going. Once the *lightest* model's budget is also exhausted, one
 * final probe attempt is made back on the heaviest model; if that also fails: for a genuine 429
 * (quota), the whole set is considered exhausted for {@link #getAllModelsExhaustedWaitHours} hours
 * — {@link #isQuotaExhausted()} holds until then (persisted, so it survives a restart); for a
 * 503/timeout, that cooldown is deliberately not recorded (see {@link Lane#callWithQuotaBackoffCascade}
 * for why) — only this one job fails. Either way, unlike a mid-cascade retry, this final-probe
 * failure *does* propagate: the call fails and its `cv_match_queue` row is dropped like any other
 * failure. While
 * {@link #isQuotaExhausted()}, {@code CvMatchService} refuses new `enqueue` calls and leaves
 * already-queued rows untouched rather than attempting them (both would just hit the same
 * exhausted set again), and {@link Lane#callWithQuotaBackoffCascade} itself fails fast without
 * attempting a call at all. On any call that finally succeeds (either path), the effective interval
 * is shrunk by 1.5x (repeatedly, one success at a time) back down toward the configured base,
 * floored at that base. Every lane's effective interval is in-memory only and is <em>not</em>
 * persisted — a restart always comes back up at the configured base, per {@link #getIntervalSecs}.
 * {@link #getEffectiveIntervalSecs} exposes {@link #configLane}'s live value for display on the
 * `/gemini-config` page.
 */
@Service
public class RateLimiterService {

    private static final Logger log = LoggerFactory.getLogger(RateLimiterService.class);

    public static final String RATE_LIMIT_INTERVAL_SECS_KEY = "gemini_rate_limit_interval_secs";
    public static final long DEFAULT_INTERVAL_SECS = 60L;

    public static final String QUOTA_MAX_ATTEMPTS_KEY = "gemini_quota_max_attempts";
    public static final long DEFAULT_QUOTA_MAX_ATTEMPTS = 10L;

    public static final String ALL_MODELS_EXHAUSTED_WAIT_HOURS_KEY = "gemini_all_models_exhausted_wait_hours";
    public static final long DEFAULT_ALL_MODELS_EXHAUSTED_WAIT_HOURS = 6L;

    /** Persisted state (not a user-editable setting): epoch millis until which new CV-match work is blocked. */
    public static final String QUOTA_EXHAUSTED_UNTIL_KEY = "gemini_quota_exhausted_until_millis";

    /** How long a finished result stays available for polling before being evicted. */
    private static final long RESULT_TTL_MS = 10 * 60 * 1000L;

    /** Ceiling for the quota-exceeded backoff: doubling never pushes a lane's effective interval past this. */
    private static final long MAX_BACKOFF_SECS = 5 * 3600L;

    public enum RequestType { TRANSLATE, VERIFY_KEY }

    @FunctionalInterface
    public interface RequestHandler {
        Map<String, Object> handle(Map<String, String> payload) throws Exception;
    }

    /** A Gemini call parameterized by which model to hit — the model varies attempt to attempt as the cascade steps down. */
    @FunctionalInterface
    public interface ModelAwareTask<T> {
        T call(String model) throws Exception;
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

    /** Carries only CV-match scoring calls ({@link #submit}), independent of {@link #configLane}. */
    private final Lane cvMatchLane = new Lane("gemini-rate-limiter-cvmatch");

    /** Carries translate and verify-key calls ({@link #enqueuePersisted}), independent of {@link #cvMatchLane}. */
    private final Lane configLane = new Lane("gemini-rate-limiter-config");

    public RateLimiterService(JsPropertyManager jsPropertyManager, GeminiRequestQueueManager requestQueueManager) {
        this.jsPropertyManager = jsPropertyManager;
        this.requestQueueManager = requestQueueManager;
    }

    /**
     * Enqueues a Gemini call on {@link #cvMatchLane} for FIFO execution and returns a future
     * completed once the task has actually run (after waiting out any remaining rate-limit
     * interval). Used by CV-match, which already durably tracks its own pending work in
     * {@code cv_match_queue}. {@code modelsHeaviestFirst} is stepped through heaviest-to-lightest
     * on quota-exceeded: see {@link Lane#callWithQuotaBackoffCascade} for the full algorithm. If
     * {@link #isQuotaExhausted()}, fails fast without attempting any Gemini call at all.
     */
    public <T> CompletableFuture<T> submit(List<String> modelsHeaviestFirst, ModelAwareTask<T> task) {
        CompletableFuture<T> future = new CompletableFuture<>();
        cvMatchLane.add(() -> {
            try {
                future.complete(cvMatchLane.callWithQuotaBackoffCascade(modelsHeaviestFirst, task));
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
     * Everything {@link Lane#callWithQuotaBackoff}/{@link Lane#callWithQuotaBackoffCascade} retry
     * in place instead of failing the call outright: a 429 quota error, a 503 ("high demand,
     * try again later"), or a connect/read timeout — all of these are typically transient and
     * clear up within seconds to minutes, unlike a genuinely exhausted quota.
     */
    private boolean isRetryableGeminiError(Throwable e) {
        return isQuotaExceeded(e) || isServiceUnavailable(e) || isTimeout(e);
    }

    /** The raw Gemini error body for an HTTP error response, or the exception message for anything else. */
    static String responseBodyOrMessage(Throwable e) {
        return e instanceof HttpStatusCodeException httpEx ? httpEx.getResponseBodyAsString() : e.getMessage();
    }

    /** Current effective inter-call delay on {@link #configLane}, in seconds, for display (e.g. on `/gemini-config`). */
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
     * Reads the configured pause (in hours) from `js_properties`, defaulting to
     * {@link #DEFAULT_ALL_MODELS_EXHAUSTED_WAIT_HOURS}. Applied by
     * {@link Lane#callWithQuotaBackoffRoundRobin} once every model in a round-robin list has
     * separately hit {@link #getQuotaMaxAttempts} on the same lap, before that lap restarts from
     * the first model.
     */
    public long getAllModelsExhaustedWaitHours() {
        return jsPropertyManager.findById(ALL_MODELS_EXHAUSTED_WAIT_HOURS_KEY)
                .map(JsProperty::getValue)
                .map(value -> {
                    try {
                        long parsed = Long.parseLong(value.trim());
                        return parsed > 0 ? parsed : DEFAULT_ALL_MODELS_EXHAUSTED_WAIT_HOURS;
                    } catch (NumberFormatException e) {
                        return DEFAULT_ALL_MODELS_EXHAUSTED_WAIT_HOURS;
                    }
                })
                .orElse(DEFAULT_ALL_MODELS_EXHAUSTED_WAIT_HOURS);
    }

    /**
     * {@code true} while CV-match is in the post-exhaustion cooldown window set by
     * {@link Lane#callWithQuotaBackoffCascade} (persisted so it survives a restart). While this is
     * {@code true}, {@code CvMatchService.enqueue} refuses new work and its worker leaves
     * already-queued rows untouched rather than attempting them (they'll all just fail the same
     * cascade again). The `/vacancies` page polls this (via `CvMatchController`) to show a red
     * banner with the remaining time.
     */
    public boolean isQuotaExhausted() {
        return System.currentTimeMillis() < getQuotaExhaustedUntilMillis();
    }

    /** Epoch millis until which {@link #isQuotaExhausted()} holds; 0 (the default) means "never recorded". */
    public long getQuotaExhaustedUntilMillis() {
        return jsPropertyManager.findById(QUOTA_EXHAUSTED_UNTIL_KEY)
                .map(JsProperty::getValue)
                .map(value -> {
                    try {
                        return Long.parseLong(value.trim());
                    } catch (NumberFormatException e) {
                        return 0L;
                    }
                })
                .orElse(0L);
    }

    /** Records "fully exhausted now" — {@link #isQuotaExhausted()} holds for the next {@link #getAllModelsExhaustedWaitHours()} hours. */
    private void recordQuotaExhausted() {
        long until = System.currentTimeMillis() + getAllModelsExhaustedWaitHours() * 3600_000L;
        jsPropertyManager.save(new JsProperty(QUOTA_EXHAUSTED_UNTIL_KEY, String.valueOf(until)));
    }

    @PreDestroy
    public void shutdown() {
        cvMatchLane.shutdown();
        configLane.shutdown();
    }

    /**
     * A single FIFO worker over its own queue, with its own rate-limit state
     * ({@code lastRunAt}/{@code effectiveIntervalSecs}) fully independent of any other lane. Both
     * lanes still read the same configured base interval ({@link #getIntervalSecs}) since it's one
     * `js_properties` setting shared across the whole Gemini key, but each backs off and recovers
     * on its own — a quota-exceeded retry loop on one lane never delays the other's queued calls.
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

        /**
         * Like {@link #callWithQuotaBackoff}, but steps down through {@code modelsHeaviestFirst} on
         * sustained failure instead of retrying a single fixed call. Retries on the same
         * {@link #isRetryableGeminiError} set as {@link #callWithQuotaBackoff} — quota-exceeded
         * (429), 503 ("high demand"), or a connect/read timeout — since a specific model being
         * temporarily overloaded (503) benefits from the same heavy→light step-down as a quota
         * error. Always starts at the heaviest model ({@code modelsHeaviestFirst.get(0)}); applies
         * the same per-model exponential backoff up to {@link #getQuotaMaxAttempts} attempts before
         * stepping down one level to the next (lighter) model, resetting the attempt counter and
         * this lane's effective interval back to the configured base (a lighter model has its own
         * independent quota/availability, so carrying over the heavier model's elevated backoff
         * wouldn't make sense). If the failure persists once the *lightest* model's budget is also
         * exhausted, makes exactly one probe attempt back on the heaviest model as a final check.
         * If that also fails: for a genuine 429 (quota), the whole configured set is considered
         * quota-exhausted — {@link #recordQuotaExhausted()} persists a cooldown
         * ({@link #getAllModelsExhaustedWaitHours()} hours out) so {@code CvMatchService} stops
         * attempting new work until it passes; for a 503/timeout, that cooldown is deliberately
         * <em>not</em> recorded (it isn't a quota problem, and the `/vacancies` banner specifically
         * reads as "quota exhausted" — misapplying it to a transient outage would be misleading),
         * this single job's call just fails and its `cv_match_queue` row is dropped like any other
         * failure. Either way, the exception propagates after the final probe — unlike
         * {@link #callWithQuotaBackoff}, that only happens after the full heavy→light→heavy sweep,
         * not after a single model's budget. Fails fast, without attempting any call, if
         * {@link #isQuotaExhausted()} already holds when this is invoked (e.g. a second queued job
         * picked up during an existing cooldown). Any non-retryable exception is not retried and
         * propagates immediately, same as {@link #callWithQuotaBackoff}.
         */
        <T> T callWithQuotaBackoffCascade(List<String> modelsHeaviestFirst, ModelAwareTask<T> task) throws Exception {
            if (isQuotaExhausted()) {
                throw new IllegalStateException("Gemini quota exhausted until "
                        + Instant.ofEpochMilli(getQuotaExhaustedUntilMillis()) + "; not attempting a call");
            }

            int level = 0;
            int attemptsOnCurrentModel = 0;
            boolean triedFallbackProbe = false;
            while (true) {
                String model = modelsHeaviestFirst.get(level);
                waitForNextSlot();
                try {
                    T result = task.call(model);
                    onGeminiCallSucceeded();
                    return result;
                } catch (Exception e) {
                    if (!isRetryableGeminiError(e)) throw e;

                    if (triedFallbackProbe) {
                        if (isQuotaExceeded(e)) {
                            long waitHours = getAllModelsExhaustedWaitHours();
                            log.warn("Gemini quota exceeded on all {} configured model(s) (final probe on heaviest model {} also failed); "
                                            + "blocking new CV-match work for {}h. Response: {}",
                                    modelsHeaviestFirst.size(), model, waitHours, responseBodyOrMessage(e));
                            recordQuotaExhausted();
                        } else {
                            log.warn("Gemini call still failing on all {} configured model(s) after retries (final probe on heaviest "
                                            + "model {} also failed) — giving up on this job without blocking new CV-match work "
                                            + "(not a quota error). Response: {}",
                                    modelsHeaviestFirst.size(), model, responseBodyOrMessage(e));
                        }
                        throw e;
                    }

                    attemptsOnCurrentModel++;
                    long maxAttempts = getQuotaMaxAttempts();
                    if (attemptsOnCurrentModel < maxAttempts) {
                        long waitSecs = onQuotaExceeded();
                        log.warn("Gemini call failed on model {} (attempt {}/{}); backing off {}s before retry. Response: {}",
                                model, attemptsOnCurrentModel, maxAttempts, waitSecs, responseBodyOrMessage(e));
                        continue;
                    }

                    attemptsOnCurrentModel = 0;
                    effectiveIntervalSecs.set(getIntervalSecs());
                    if (level < modelsHeaviestFirst.size() - 1) {
                        level++;
                        log.warn("Gemini call failed on model {} after {} attempt(s); stepping down to lighter model {}.",
                                model, maxAttempts, modelsHeaviestFirst.get(level));
                        continue;
                    }

                    log.warn("Gemini call failed on lightest model {} after {} attempt(s); probing heaviest model {} once before giving up.",
                            model, maxAttempts, modelsHeaviestFirst.get(0));
                    level = 0;
                    triedFallbackProbe = true;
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

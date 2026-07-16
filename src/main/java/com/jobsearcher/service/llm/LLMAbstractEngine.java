package com.jobsearcher.service.llm;

import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.service.RateLimiterService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Base class for a single LLM provider (Gemini, Ollama, ...): serializes calls through its own
 * FIFO {@link Lane} enforcing a minimum delay between consecutive calls (subclass-configured), and
 * steps through {@link #configuredModels()} heaviest-to-lightest on a retryable failure
 * ({@link #isRetryable}) — same heavy&rarr;light&rarr;one-final-probe-on-heaviest algorithm
 * previously in {@code RateLimiterService.Lane.callWithQuotaBackoffCascade}, now provider-agnostic
 * so each engine only supplies the parts that actually differ between providers: how to build/send
 * a request ({@link #callModel}), how to read the model's answer out of the raw response
 * ({@link #extractText}), which failures are worth retrying ({@link #isRetryable}), and its own
 * rate/attempt settings. What happens once <em>every</em> model has exhausted its attempts and the
 * final probe on the heaviest model also fails is provider-specific too (a real Gemini quota-exceeded
 * should block new work for hours; a local Ollama instance being briefly unreachable shouldn't) —
 * see {@link #onAllModelsExhausted} and {@link #isQuotaExhausted()}.
 *
 * <p>{@link RateLimiterService#getEngine()} picks which concrete engine is active (persisted
 * `js_properties` key {@code llm_active_provider}) for {@link com.jobsearcher.service.CvMatchService}
 * to call.
 */
public abstract class LLMAbstractEngine {

    private static final Logger log = LoggerFactory.getLogger(LLMAbstractEngine.class);

    /** Ceiling for the failure backoff: doubling never pushes the lane's effective interval past this. */
    protected static final long MAX_BACKOFF_SECS = 5 * 3600L;

    protected final JsPropertyManager jsPropertyManager;
    private final Lane lane;

    protected LLMAbstractEngine(JsPropertyManager jsPropertyManager) {
        this.jsPropertyManager = jsPropertyManager;
        this.lane = new Lane(getProviderId().name().toLowerCase(Locale.ROOT) + "-llm-lane");
    }

    /** Which provider this engine implements — also the {@code llm_active_provider} value ({@link RateLimiterService#getEngine()}) that selects it. */
    public abstract LlmProvider getProviderId();

    /** {@code true} once enough is configured (key/URL, at least one model) to attempt a call. */
    public abstract boolean isConfigured();

    /** Cascade order, heaviest first, lightest last. Empty means nothing configured. */
    protected abstract List<String> configuredModels();

    /** Sends the actual request for {@code model} and returns the parsed JSON response body. */
    protected abstract Map<String, Object> callModel(String model, String prompt) throws Exception;

    /** Pulls the model's answer text out of {@link #callModel}'s response. */
    protected abstract String extractText(Map<String, Object> response);

    /** Whether a failure is transient and worth retrying/stepping down through the cascade rather than failing the whole call immediately. */
    protected abstract boolean isRetryable(Throwable e);

    /** Configured minimum delay between consecutive calls, in seconds — also used by callers (e.g. queue ETA display) outside this engine. */
    public abstract long getIntervalSecs();

    /** Attempts allowed on a single model (initial call included) before stepping down to the next. */
    protected abstract long getMaxAttemptsPerModel();

    /** {@code true} while this engine is in a post-exhaustion cooldown and should refuse new work. Default: never. */
    public boolean isQuotaExhausted() {
        return false;
    }

    /** Epoch millis until which {@link #isQuotaExhausted()} holds; 0 if not applicable/not recorded. */
    public long getQuotaExhaustedUntilMillis() {
        return 0L;
    }

    /**
     * Called once, after the retryable failure persists through the full heavy&rarr;light sweep and
     * the one final probe back on the heaviest model. Default: log only. Gemini overrides this to
     * record an hours-long cooldown ({@link #isQuotaExhausted()}) on a genuine quota error.
     */
    protected void onAllModelsExhausted(Throwable finalError) {
        log.warn("{}: call still failing on all {} configured model(s) after retries. {}",
                getProviderId(), configuredModels().size(), RateLimiterService.responseBodyOrMessage(finalError));
    }

    /** Current effective inter-call delay, in seconds, for display on the config page. */
    public long getEffectiveIntervalSecs() {
        return lane.getEffectiveIntervalSecs();
    }

    /** Number of calls currently queued or in-flight on this engine's lane. */
    public int getQueueSize() {
        return lane.size();
    }

    /**
     * Enqueues {@code prompt} for FIFO execution on this engine's lane and blocks until it has
     * actually run (after waiting out the rate-limit interval and any retries/cascade steps),
     * returning the extracted answer text.
     */
    public final String submit(String prompt) throws Exception {
        if (isQuotaExhausted()) {
            throw new IllegalStateException(getProviderId() + " is in cooldown; not attempting a call");
        }
        CompletableFuture<String> future = new CompletableFuture<>();
        lane.add(() -> {
            try {
                future.complete(runCascade(prompt));
            } catch (Exception e) {
                future.completeExceptionally(e);
            }
        });
        try {
            return future.get();
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception ex) throw ex;
            throw e;
        }
    }

    private String runCascade(String prompt) throws Exception {
        List<String> models = configuredModels();
        if (models.isEmpty()) {
            throw new IllegalStateException("No model configured for " + getProviderId());
        }

        int level = 0;
        int attemptsOnCurrentModel = 0;
        boolean triedFallbackProbe = false;
        while (true) {
            String model = models.get(level);
            lane.waitForNextSlot();
            try {
                Map<String, Object> response = callModel(model, prompt);
                lane.onCallSucceeded();
                return extractText(response);
            } catch (Exception e) {
                if (!isRetryable(e)) throw e;

                if (triedFallbackProbe) {
                    onAllModelsExhausted(e);
                    throw e;
                }

                attemptsOnCurrentModel++;
                long maxAttempts = getMaxAttemptsPerModel();
                if (attemptsOnCurrentModel < maxAttempts) {
                    long waitSecs = lane.onFailureBackoff();
                    log.warn("{}: call failed on model {} (attempt {}/{}); backing off {}s before retry. {}",
                            getProviderId(), model, attemptsOnCurrentModel, maxAttempts, waitSecs,
                            RateLimiterService.responseBodyOrMessage(e));
                    continue;
                }

                attemptsOnCurrentModel = 0;
                lane.resetToBase();
                if (level < models.size() - 1) {
                    level++;
                    log.warn("{}: model {} exhausted after {} attempt(s); stepping down to lighter model {}.",
                            getProviderId(), model, maxAttempts, models.get(level));
                    continue;
                }

                log.warn("{}: lightest model {} exhausted after {} attempt(s); probing heaviest model {} once before giving up.",
                        getProviderId(), model, maxAttempts, models.get(0));
                level = 0;
                triedFallbackProbe = true;
            }
        }
    }

    @PreDestroy
    public void shutdown() {
        lane.shutdown();
    }

    /**
     * A single FIFO worker enforcing this engine's own minimum inter-call delay, independent of
     * any other engine's lane — mirrors {@code RateLimiterService.Lane} but reads its configured
     * base interval from the owning engine ({@link LLMAbstractEngine#getIntervalSecs()}) instead of
     * a fixed Gemini-only setting.
     */
    private final class Lane {
        private final BlockingQueue<Runnable> queue = new LinkedBlockingQueue<>();
        private final ExecutorService worker;
        private volatile long lastRunAt = 0L;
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

        void waitForNextSlot() throws InterruptedException {
            long intervalMs = currentIntervalSecs() * 1000L;
            long waitMs = intervalMs - (System.currentTimeMillis() - lastRunAt);
            if (waitMs > 0) {
                Thread.sleep(waitMs);
            }
            lastRunAt = System.currentTimeMillis();
        }

        long onFailureBackoff() {
            long doubled = Math.min(currentIntervalSecs() * 2, MAX_BACKOFF_SECS);
            effectiveIntervalSecs.set(doubled);
            return doubled;
        }

        void onCallSucceeded() {
            long configured = getIntervalSecs();
            long current = effectiveIntervalSecs.get();
            if (current > configured) {
                effectiveIntervalSecs.set(Math.max((long) (current / 1.5), configured));
            }
        }

        void resetToBase() {
            effectiveIntervalSecs.set(getIntervalSecs());
        }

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
                    log.warn("{} lane task failed unexpectedly: {}", getProviderId(), e.getMessage());
                }
            }
        }

        void shutdown() {
            worker.shutdownNow();
        }
    }
}

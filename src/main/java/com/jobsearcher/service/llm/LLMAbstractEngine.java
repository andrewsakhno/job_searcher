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
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Base class for a single LLM provider (Gemini, Ollama, ...): serializes calls through a per-model
 * FIFO {@link Lane} (one lane per configured model name, created on demand in {@link #laneFor}) so
 * calls to <em>different</em> models never serialize against, or share rate-limit/backoff state with,
 * each other — while calls to the <em>same</em> model stay strictly FIFO on that model's own single
 * worker. Each lane enforces a minimum delay between consecutive calls (subclass-configured), and the
 * cascade steps through {@link #configuredModels()} heaviest-to-lightest on a retryable failure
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
    /** One FIFO lane per model name — created lazily by {@link #laneFor(String)} so per-model pacing/backoff state never bleeds across models. */
    private final Map<String, Lane> lanesByModel = new ConcurrentHashMap<>();

    protected LLMAbstractEngine(JsPropertyManager jsPropertyManager) {
        this.jsPropertyManager = jsPropertyManager;
    }

    /** The lane dedicated to {@code model}, created on first use (thread name {@code <provider>-<model>-llm-lane}). */
    private Lane laneFor(String model) {
        return lanesByModel.computeIfAbsent(model,
                m -> new Lane(getProviderId().name().toLowerCase(Locale.ROOT) + "-" + m + "-llm-lane", m));
    }

    /** Which provider this engine implements — also the {@code llm_active_provider} value ({@link RateLimiterService#getEngine()}) that selects it. */
    public abstract LlmProvider getProviderId();

    /** {@code true} once enough is configured (key/URL, at least one model) to attempt a call. */
    public abstract boolean isConfigured();

    /** Cascade order, heaviest first, lightest last. Empty means nothing configured. */
    protected abstract List<String> configuredModels();

    /**
     * Sends the actual request for {@code model} and returns the parsed JSON response body.
     * {@code options} is {@code null} for every call site that doesn't need to override the
     * provider's own default sampling — see {@link SamplingOptions}.
     */
    protected abstract Map<String, Object> callModel(String model, List<ConversationTurn> turns, SamplingOptions options) throws Exception;

    /**
     * Flattens a multi-turn conversation into one prompt string, for a provider whose call has no
     * native multi-turn equivalent (see {@link LLMOllamaEngine#callModel}). A single-turn list — what
     * every existing one-shot caller builds — round-trips to exactly that turn's text unchanged, so
     * this changes nothing for a provider that never receives more than one turn.
     */
    protected static String flattenTurns(List<ConversationTurn> turns) {
        if (turns.size() == 1) {
            return turns.get(0).text();
        }
        StringBuilder sb = new StringBuilder(turns.get(0).text());
        for (int i = 1; i < turns.size(); i++) {
            ConversationTurn t = turns.get(i);
            sb.append("\n\n").append(t.role() == ConversationTurn.Role.MODEL ? "YOU (previous turn): " : "CANDIDATE: ").append(t.text());
        }
        return sb.toString();
    }

    /** Pulls the model's answer text out of {@link #callModel}'s response. */
    protected abstract String extractText(Map<String, Object> response);

    /**
     * Embeds {@code text} into this provider's vector space for {@code com.jobsearcher.service.VacancyScoreCacheService}'s
     * semantic cache — a direct, unpaced call (unlike {@link #submit}) since embedding calls are cheap
     * and callers already treat a failure here as "cache unavailable, fall back to a normal LLM score"
     * rather than something worth retrying/queuing.
     */
    public abstract float[] embed(String text) throws Exception;

    /** Which embedding model {@link #embed} currently uses — part of the semantic cache's lookup key, since vectors from different models aren't comparable. */
    public abstract String getEmbeddingModelId();

    /** Whether a failure is transient and worth retrying/stepping down through the cascade rather than failing the whole call immediately. */
    protected abstract boolean isRetryable(Throwable e);

    /** Short human-readable summary of a retryable failure (e.g. "429 quota exceeded", "503 model overloaded", "connect/read timeout") — shown next to the effective interval on `/llm-config` so an elevated backoff is explainable at a glance. Default falls back to the raw response body/message; {@link LLMGeminiEngine} overrides this with proper categorization. */
    protected String describeFailure(Throwable e) {
        return RateLimiterService.responseBodyOrMessage(e);
    }

    /**
     * Called on every retryable failure, before the normal same-model-retry/step-down handling — lets
     * a subclass force an immediate jump to a different cascade level instead of that normal handling
     * (skipping any further retries/backoff on the current level and every level in between). Default:
     * no override ({@code -1}). {@link LLMGeminiEngine} uses this so a free-tier model jumps straight
     * to the first paid model instead of retrying/stepping through the rest of the free tier — on a
     * genuine 429 (quota genuinely exhausted), a 503 (provider says it's overloaded right now), or two
     * {@code consecutiveSameReasonFailures} of the same kind in a row (a single connect/read timeout
     * can be a one-off blip, but two straight is treated as the free endpoint being unreachable) — none
     * of those are worth waiting out the free tier's own backoff for.
     *
     * @param consecutiveSameReasonFailures how many failures in a row on this model (including this
     *                                       one) {@link #describeFailure} classified the same way —
     *                                       reset to 1 whenever the reason changes or the cascade
     *                                       moves to a different model.
     */
    protected int forceLevelOnFailure(String model, Throwable e, List<String> models, int currentLevel,
                                       int consecutiveSameReasonFailures) {
        return -1;
    }

    /** Configured minimum delay between consecutive calls, in seconds — also used by callers (e.g. queue ETA display) outside this engine. */
    public abstract long getIntervalSecs();

    /**
     * Same as {@link #getIntervalSecs()} but scoped to a specific model — default just delegates to
     * the no-arg version. Overridden by {@link LLMGeminiEngine} so its free-tier models (own key,
     * typically a stricter per-minute limit) can pace independently of the paid-tier models sharing
     * the same cascade/lane machinery.
     */
    public long getIntervalSecs(String model) {
        return getIntervalSecs();
    }

    /** Attempts allowed on a single model (initial call included) before stepping down to the next. */
    protected abstract long getMaxAttemptsPerModel();

    /** Same as {@link #getMaxAttemptsPerModel()} but scoped to a specific model — default delegates to the no-arg version; overridden by {@link LLMGeminiEngine} for its free/paid tiers. */
    protected long getMaxAttemptsPerModel(String model) {
        return getMaxAttemptsPerModel();
    }

    /** {@code true} while this engine is in a post-exhaustion cooldown and should refuse new work. Default: never. */
    public boolean isQuotaExhausted() {
        return false;
    }

    /**
     * Models currently flagged as unavailable (e.g. retired/renamed by the provider — see
     * {@link LLMGeminiEngine#onModelFailed}), for the `/llm-config` UI to mark red. Default: none —
     * only Gemini currently distinguishes "this model doesn't exist anymore" from an ordinary
     * transient failure.
     */
    public List<String> unavailableModels() {
        return List.of();
    }

    /** Called whenever a single attempt on {@code model} fails, whether or not the cascade steps down as a result. Default: no-op; Gemini overrides this to flag a retired model (see {@link #unavailableModels()}). */
    protected void onModelFailed(String model, Throwable e) {
    }

    /** Called when {@code model} answers successfully — Gemini uses this to clear a stale unavailable-flag if the model starts working again. Default: no-op. */
    protected void onModelSucceeded(String model) {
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

    /** Current effective inter-call delay, in seconds, for display on the config page — the max across all per-model lanes, or the configured base if no lane has been created yet. */
    public long getEffectiveIntervalSecs() {
        if (lanesByModel.isEmpty()) {
            return getIntervalSecs();
        }
        long max = 0L;
        for (Lane lane : lanesByModel.values()) {
            max = Math.max(max, lane.getEffectiveIntervalSecs());
        }
        return max;
    }

    /**
     * Same as {@link #getEffectiveIntervalSecs()} but restricted to the given models' own lanes —
     * lets a caller with multiple model tiers sharing one engine (Gemini's free/paid cascades) show
     * an effective interval scoped to just its own tier. A model with no lane created yet falls back
     * to its own configured {@link #getIntervalSecs(String)}.
     */
    public long getEffectiveIntervalSecs(List<String> models) {
        if (models.isEmpty()) {
            return getIntervalSecs();
        }
        long max = 0L;
        for (String model : models) {
            Lane lane = lanesByModel.get(model);
            max = Math.max(max, lane != null ? lane.getEffectiveIntervalSecs() : getIntervalSecs(model));
        }
        return max;
    }

    /** Why {@link #getEffectiveIntervalSecs()} is currently elevated above its configured base — empty once no lane is backed off. When more than one lane is elevated, reports the one with the largest interval (mirrors which lane {@link #getEffectiveIntervalSecs()} itself reads). */
    public String getBackoffReason() {
        return backoffReasonAmong(lanesByModel.values());
    }

    /** Same as {@link #getBackoffReason()} but restricted to the given models' own lanes — mirrors {@link #getEffectiveIntervalSecs(List)}. */
    public String getBackoffReason(List<String> models) {
        List<Lane> lanes = models.stream().map(lanesByModel::get).filter(java.util.Objects::nonNull).toList();
        return backoffReasonAmong(lanes);
    }

    private String backoffReasonAmong(java.util.Collection<Lane> lanes) {
        long max = 0L;
        String reason = "";
        for (Lane lane : lanes) {
            long interval = lane.getEffectiveIntervalSecs();
            if (interval > max) {
                max = interval;
                reason = lane.getBackoffReason();
            }
        }
        return reason;
    }

    /** Number of calls currently queued or in-flight across this engine's per-model lanes. */
    public int getQueueSize() {
        int total = 0;
        for (Lane lane : lanesByModel.values()) {
            total += lane.size();
        }
        return total;
    }

    /**
     * Enqueues {@code prompt} for FIFO execution on this engine's lane and blocks until it has
     * actually run (after waiting out the rate-limit interval and any retries/cascade steps),
     * returning the extracted answer text. Starts the cascade on the heaviest configured model.
     */
    public final String submit(String prompt) throws Exception {
        return runOnLane(() -> runCascade(List.of(ConversationTurn.user(prompt)), null, false, null)).text();
    }

    /**
     * The answer text plus the model that actually produced it — which is <em>not</em> necessarily the
     * requested/preferred one, since {@link #runCascade} may have stepped down (or probed back up)
     * through {@link #configuredModels()} on retryable failures. Callers that only need the text use
     * {@link #submit}/{@link #submitFrom}; callers that must record provenance (e.g. the LoRA
     * fine-tuning capture in {@code CvMatchService}/{@code RetrainService}) use {@link #submitFromWithModel}.
     */
    public record LlmAnswer(String text, String model) {}

    /** {@link LlmAnswer#model()} reported for an answer supplied by an external model (see {@link ExternalLlmContext}). */
    public static final String EXTERNAL_MODEL_ID = "external";

    /**
     * Same as {@link #submit}, but starts on the <em>lightest</em> configured model instead of the
     * heaviest — for calls cheap/simple enough that the heaviest model is overkill (e.g. a one-word
     * classification), so they don't spend the same expensive top-tier model as CV generation/matching.
     * Falls back exactly like {@link #submit} does: if the lightest model exhausts its attempts, it
     * gets one final probe on the heaviest model before giving up — same resilience, just flipped
     * starting point, reusing {@link #runCascade}'s existing step logic unchanged.
     */
    public final String submitPreferLightest(String prompt) throws Exception {
        return runOnLane(() -> runCascade(List.of(ConversationTurn.user(prompt)), null, true, null)).text();
    }

    /**
     * Same cascade as {@link #submit}, but starts at {@code preferredModel} if it is currently one
     * of {@link #configuredModels()} — falls back to exactly {@link #submit}'s behavior (heaviest,
     * index 0) when {@code preferredModel} is blank or not in the current cascade. Still steps down
     * through the remaining lighter models on a retryable failure, same resilience as {@link #submit}.
     */
    public final String submitFrom(String prompt, String preferredModel) throws Exception {
        return submitFrom(prompt, preferredModel, false);
    }

    /** Same as {@link #submitFrom(String, String)} but falls back to {@code preferLightest} (see {@link #submitPreferLightest}) instead of always the heaviest model when {@code preferredModel} is blank or not currently configured — used by EMAIL_CLASSIFY's model override, which otherwise prefers the lightest model. */
    public final String submitFrom(String prompt, String preferredModel, boolean preferLightest) throws Exception {
        return runOnLane(() -> runCascade(List.of(ConversationTurn.user(prompt)), preferredModel, preferLightest, null)).text();
    }

    /**
     * Exactly {@link #submitFrom(String, String)}, but also reports which model the cascade actually
     * landed on — the requested {@code preferredModel} only when the very first attempt succeeded,
     * otherwise whichever model {@link #runCascade} stepped down (or probed back up) to. Recording
     * the *stated* preferred model instead would mislabel a captured bad answer whenever the cascade
     * moved, which is exactly the case a fine-tuning dataset must not get wrong.
     */
    public final LlmAnswer submitFromWithModel(String prompt, String preferredModel) throws Exception {
        return submitFromWithModel(prompt, preferredModel, null);
    }

    /**
     * Same as {@link #submitFromWithModel(String, String)}, but pins the provider's sampling to
     * {@code options} instead of its own default — see {@link SamplingOptions}. Used by callers
     * (currently {@code FacebookPostRelevanceService}) scoring the same input repeatably, where the
     * provider's default (non-zero) temperature would otherwise make identical repeat calls return
     * different answers.
     */
    public final LlmAnswer submitFromWithModel(String prompt, String preferredModel, SamplingOptions options) throws Exception {
        return runOnLane(() -> runCascade(List.of(ConversationTurn.user(prompt)), preferredModel, false, options));
    }

    /**
     * Multi-turn analogue of {@link #submitFrom(String, String)} — same cascade/backoff/model-selection
     * semantics, but the provider sees genuine conversation turns ({@link ConversationTurn}) rather than
     * one flattened prompt, when it has a native way to represent that (see {@link LLMGeminiEngine});
     * providers without one flatten the list themselves ({@link #flattenTurns}). Used by the Knowledge
     * Bank AI-assistant dialogue, the only currently multi-turn caller.
     */
    public final String submitFrom(List<ConversationTurn> turns, String preferredModel) throws Exception {
        return runOnLane(() -> runCascade(turns, preferredModel, false, null)).text();
    }

    /** Multi-turn analogue of {@link #submitFromWithModel(String, String)} — see {@link #submitFrom(List, String)}. */
    public final LlmAnswer submitFromWithModel(List<ConversationTurn> turns, String preferredModel) throws Exception {
        return runOnLane(() -> runCascade(turns, preferredModel, false, null));
    }

    private interface CascadeCall {
        LlmAnswer run() throws Exception;
    }

    private LlmAnswer runOnLane(CascadeCall call) throws Exception {
        // With an external context active the cooldown is handled in runCascade (defer / replay), not thrown here.
        if (isQuotaExhausted() && ExternalLlmContext.current() == null) {
            throw new IllegalStateException(getProviderId() + " is in cooldown; not attempting a call");
        }
        // Per-model lane dispatch happens inside runCascade (via Lane#callAttempt), not here — the
        // engine-wide cooldown check above still guards the whole call.
        return call.run();
    }

    /**
     * @param preferredModel when non-null, non-blank, and currently one of {@link #configuredModels()},
     *                       the cascade starts at that model — this takes priority over
     *                       {@code preferLightest} ({@link #submitFrom}); otherwise the starting point
     *                       falls back to {@code preferLightest}.
     * @param preferLightest {@code false} starts at the heaviest model (index 0, {@link #submit}'s
     *                       behavior); {@code true} starts at the lightest (last index,
     *                       {@link #submitPreferLightest}) — everything else (per-model retry/backoff,
     *                       stepping through the remaining models, the final probe once the starting
     *                       direction's models are exhausted) is unchanged either way.
     */
    private LlmAnswer runCascade(List<ConversationTurn> turns, String preferredModel, boolean preferLightest, SamplingOptions options) throws Exception {
        ExternalLlmContext external = ExternalLlmContext.current();
        if (external == null) {
            return runModelCascade(turns, preferredModel, preferLightest, options);
        }
        var supplied = external.nextResponse();
        if (supplied.isPresent()) {
            return new LlmAnswer(supplied.get(), EXTERNAL_MODEL_ID);
        }
        if (external.getMode() != ExternalLlmContext.Mode.DEFER_ON_UNAVAILABLE) {
            throw new ExternalLlmDeferredException(flattenTurns(turns));
        }
        if (!isConfigured() || isQuotaExhausted()) {
            throw new ExternalLlmDeferredException(flattenTurns(turns));
        }
        try {
            return runModelCascade(turns, preferredModel, preferLightest, options);
        } catch (IllegalStateException e) {
            // No model configured / provider cooldown: the provider cannot serve this call at all.
            throw new ExternalLlmDeferredException(flattenTurns(turns));
        } catch (Exception e) {
            if (isRetryable(e)) throw new ExternalLlmDeferredException(flattenTurns(turns));
            throw e;
        }
    }

    private LlmAnswer runModelCascade(List<ConversationTurn> turns, String preferredModel, boolean preferLightest, SamplingOptions options) throws Exception {
        List<String> models = configuredModels();
        if (models.isEmpty()) {
            throw new IllegalStateException("No model configured for " + getProviderId());
        }

        int level;
        if (preferredModel != null && !preferredModel.isBlank() && models.contains(preferredModel)) {
            level = models.indexOf(preferredModel);
        } else {
            level = preferLightest ? models.size() - 1 : 0;
        }
        int attemptsOnCurrentModel = 0;
        int consecutiveSameReasonFailures = 0;
        String lastFailureReason = null;
        boolean triedFallbackProbe = false;
        while (true) {
            String model = models.get(level);
            Lane lane = laneFor(model);
            try {
                Map<String, Object> response = lane.callAttempt(() -> callModel(model, turns, options));
                onModelSucceeded(model);
                return new LlmAnswer(extractText(response), model);
            } catch (Exception e) {
                onModelFailed(model, e);
                if (!isRetryable(e)) throw e;

                String reason = describeFailure(e);
                consecutiveSameReasonFailures = reason.equals(lastFailureReason) ? consecutiveSameReasonFailures + 1 : 1;
                lastFailureReason = reason;

                int forcedLevel = forceLevelOnFailure(model, e, models, level, consecutiveSameReasonFailures);
                if (forcedLevel >= 0 && forcedLevel < models.size() && forcedLevel != level) {
                    lane.resetToBase();
                    attemptsOnCurrentModel = 0;
                    consecutiveSameReasonFailures = 0;
                    lastFailureReason = null;
                    level = forcedLevel;
                    log.warn("{}: call failed on model {} ({}); jumping straight to {} instead of retrying/stepping through the rest of the cascade.",
                            getProviderId(), model, reason, models.get(level));
                    continue;
                }

                if (triedFallbackProbe) {
                    onAllModelsExhausted(e);
                    throw e;
                }

                attemptsOnCurrentModel++;
                long maxAttempts = getMaxAttemptsPerModel(model);
                if (attemptsOnCurrentModel < maxAttempts) {
                    long waitSecs = lane.onFailureBackoff(reason);
                    log.warn("{}: call failed on model {} (attempt {}/{}); backing off {}s before retry. {}",
                            getProviderId(), model, attemptsOnCurrentModel, maxAttempts, waitSecs, reason);
                    continue;
                }

                attemptsOnCurrentModel = 0;
                consecutiveSameReasonFailures = 0;
                lastFailureReason = null;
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
        lanesByModel.values().forEach(Lane::shutdown);
    }

    /**
     * A single FIFO worker for one model, enforcing that model's own minimum inter-call delay and
     * backoff state independently of every other model's lane (and of any other engine's lanes) —
     * mirrors {@code RateLimiterService.Lane} but reads its configured base interval from the owning
     * engine ({@link LLMAbstractEngine#getIntervalSecs()}) instead of a fixed Gemini-only setting.
     * One instance exists per configured model name (see {@link LLMAbstractEngine#laneFor(String)}).
     */
    private final class Lane {
        private final BlockingQueue<Runnable> queue = new LinkedBlockingQueue<>();
        private final ExecutorService worker;
        /** The model this lane paces — passed to the model-aware {@link #getIntervalSecs(String)} so free/paid-tier models (Gemini) can have different configured intervals. */
        private final String model;
        private volatile long lastRunAt = 0L;
        private final AtomicLong effectiveIntervalSecs = new AtomicLong(0L);
        /** Why {@link #effectiveIntervalSecs} is currently elevated (see {@link #onFailureBackoff}) — cleared whenever the interval drops back to (or starts below) the configured base. */
        private volatile String backoffReason = "";

        Lane(String threadName, String model) {
            this.model = model;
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

        /**
         * Runs one attempt on this lane's own worker thread — waits out the inter-call interval,
         * invokes {@code attempt}, and (on success) applies the lane's backoff-recovery bookkeeping
         * before returning — while the calling thread blocks on the result. Queues FIFO behind any
         * other attempts already pending on this same (per-model) lane.
         */
        <T> T callAttempt(Callable<T> attempt) throws Exception {
            CompletableFuture<T> future = new CompletableFuture<>();
            add(() -> {
                try {
                    waitForNextSlot();
                    T result = attempt.call();
                    onCallSucceeded();
                    future.complete(result);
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

        long onFailureBackoff(String reason) {
            long doubled = Math.min(currentIntervalSecs() * 2, MAX_BACKOFF_SECS);
            effectiveIntervalSecs.set(doubled);
            backoffReason = reason;
            return doubled;
        }

        void onCallSucceeded() {
            long configured = getIntervalSecs(model);
            long current = effectiveIntervalSecs.get();
            if (current > configured) {
                effectiveIntervalSecs.set(Math.max((long) (current / 1.5), configured));
            } else {
                backoffReason = "";
            }
        }

        void resetToBase() {
            effectiveIntervalSecs.set(getIntervalSecs(model));
            backoffReason = "";
        }

        private long currentIntervalSecs() {
            long configured = getIntervalSecs(model);
            long current = effectiveIntervalSecs.get();
            if (current < configured) {
                effectiveIntervalSecs.set(configured);
                backoffReason = "";
                return configured;
            }
            return current;
        }

        long getEffectiveIntervalSecs() {
            return currentIntervalSecs();
        }

        String getBackoffReason() {
            return backoffReason;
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

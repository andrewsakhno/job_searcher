package com.jobsearcher.service.llm;

import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.service.RateLimiterService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Gemini {@link LLMAbstractEngine}: builds the {@code generateContent} request/URL, and records an
 * hours-long cooldown ({@link #isQuotaExhausted()}) once the full heavy&rarr;light cascade plus
 * final probe all fail on a genuine 429 — see {@link #onAllModelsExhausted}. Settings are read fresh
 * from `js_properties` on every call so a key/model/rate-limit change saved on `/llm-config` applies
 * immediately, including mid-retry.
 *
 * <p><b>Free/paid tiers:</b> Google issues a separate "free" API key (its own, typically stricter,
 * per-minute quota) from the "paid" key configured for billing. {@link #configuredModels()} exposes
 * both tiers as ONE cascade — every configured free model (heaviest&rarr;lightest), followed by
 * every configured paid model (heaviest&rarr;lightest) — so a normal call always tries the free key
 * first and only starts spending the paid key once the whole free tier's attempts are used up on
 * this call, all within the base class's existing heavy&rarr;light&rarr;final-probe algorithm with
 * no extra persisted state. Which key/interval/max-attempts apply is resolved per-model via
 * {@link #isFreeModel(String)} — a model belongs to whichever of {@link #FREE_MODELS_KEY}/
 * {@link #MODELS_KEY} it was selected into on `/llm-config`, never both. When the same model name is
 * configured in both tiers, {@link #configuredModels()} tags the paid occurrence with
 * {@link #PAID_DUPLICATE_SUFFIX} so the two cascade slots get distinct {@link LLMAbstractEngine} lanes
 * and never conflate one tier's key/backoff/attempt state with the other's; see
 * {@link #paidCascadeModels()}/{@link #stripTierSuffix(String)}. {@link #onAllModelsExhausted}
 * (the hours-long block-everything cooldown) therefore now only fires once BOTH tiers, combined,
 * have failed the full cascade plus final probe — i.e. the existing persisted wait state effectively
 * represents "even the paid key is exhausted", not just "free is exhausted".
 */
@Service
public class LLMGeminiEngine extends LLMAbstractEngine {

    private static final Logger log = LoggerFactory.getLogger(LLMGeminiEngine.class);

    public static final String API_KEY_KEY = "gemini_api_key";
    public static final String MODELS_KEY = "gemini_models";
    /** Full model catalog from the last successful "Verify" (CSV, sorted) — separate from {@link #MODELS_KEY}'s chosen/ordered subset, so the picker can be re-shown without re-verifying. */
    public static final String VERIFIED_MODELS_KEY = "gemini_verified_models";
    public static final String ALL_MODELS_EXHAUSTED_WAIT_HOURS_KEY = "gemini_all_models_exhausted_wait_hours";
    public static final long DEFAULT_ALL_MODELS_EXHAUSTED_WAIT_HOURS = 6L;
    /** CSV of models (same {@code models/}-prefixed form as {@link #MODELS_KEY}) that most recently 404'd — "no longer available" per Google — so `/llm-config` can mark them red. Cleared per-model the moment it answers successfully again. */
    public static final String UNAVAILABLE_MODELS_KEY = "gemini_unavailable_models";

    /** Persisted state (not a user-editable setting): epoch millis until which new work is blocked. */
    public static final String QUOTA_EXHAUSTED_UNTIL_KEY = "gemini_quota_exhausted_until_millis";

    /** Free-tier mirrors of the keys above — same shape/semantics, own key, own model cascade, own rate limit, tried first on every call. See class Javadoc. */
    public static final String FREE_API_KEY_KEY = "gemini_free_api_key";
    public static final String FREE_MODELS_KEY = "gemini_free_models";
    public static final String FREE_VERIFIED_MODELS_KEY = "gemini_free_verified_models";
    public static final String FREE_UNAVAILABLE_MODELS_KEY = "gemini_free_unavailable_models";
    public static final String FREE_RATE_LIMIT_INTERVAL_SECS_KEY = "gemini_free_rate_limit_interval_secs";
    public static final long FREE_DEFAULT_INTERVAL_SECS = 60L;
    public static final String FREE_QUOTA_MAX_ATTEMPTS_KEY = "gemini_free_quota_max_attempts";
    public static final long FREE_DEFAULT_QUOTA_MAX_ATTEMPTS = 10L;

    public static final String EMBEDDING_MODEL_KEY = "gemini_embedding_model";
    /** {@code text-embedding-004} was retired (embedContent now 404s for it); {@code gemini-embedding-001} is its GA replacement. */
    public static final String DEFAULT_EMBEDDING_MODEL = "gemini-embedding-001";
    /** Must match {@code EMBEDDING_DIM} in {@link com.jobsearcher.service.KnowledgeBankEntryEmbeddingService} and {@link com.jobsearcher.service.VacancyScoreCacheService} (both hardcode {@code vector(768)}, sized for the old default and Ollama's {@code nomic-embed-text}). gemini-embedding-001 defaults to 3072 dims, so this is passed explicitly to truncate via MRL. */
    private static final int EMBEDDING_OUTPUT_DIM = 768;

    /**
     * Appended to a paid-tier cascade entry when the same model name is also configured in the free
     * tier — without this, {@link LLMAbstractEngine}'s name-keyed lanes and this class's name-based
     * {@link #isFreeModel(String)} cannot tell the two cascade slots apart, so a "jump to paid" on
     * free-quota exhaustion silently lands back on the free lane (same key, same 10-attempt/free-backoff
     * policy) instead of the paid one. Stripped back off in {@link #callModel} and before touching the
     * persisted unavailable-models lists — Google's API never sees it.
     */
    private static final String PAID_DUPLICATE_SUFFIX = "#paid";

    private final RestTemplate restTemplate;

    public LLMGeminiEngine(JsPropertyManager jsPropertyManager, RestTemplate restTemplate) {
        super(jsPropertyManager);
        this.restTemplate = restTemplate;
    }

    @Override
    public LlmProvider getProviderId() {
        return LlmProvider.GEMINI;
    }

    @Override
    public boolean isConfigured() {
        return (!currentApiKey().isBlank() && !configuredPaidModels().isEmpty())
                || (!currentFreeApiKey().isBlank() && !configuredFreeModels().isEmpty());
    }

    /** Reads the current Gemini (paid) API key fresh from `js_properties` — never cached, so a key rotated on `/llm-config` applies to the very next call, including a retry mid backoff. */
    public String currentApiKey() {
        return jsPropertyManager.findById(API_KEY_KEY).map(JsProperty::getValue).orElse("");
    }

    /** Reads the current free-tier Gemini API key fresh from `js_properties`. Blank if the free tier isn't configured. */
    public String currentFreeApiKey() {
        return jsPropertyManager.findById(FREE_API_KEY_KEY).map(JsProperty::getValue).orElse("");
    }

    /**
     * The paid-tier model cascade chosen on `/llm-config` (`js_properties` key {@code gemini_models},
     * comma-separated, heaviest first). The models.list response's `name` field is already prefixed
     * ("models/gemini-2.5-flash") — strip it before rebuilding the generateContent URL.
     */
    public List<String> configuredPaidModels() {
        return modelsFromCsv(MODELS_KEY);
    }

    /** Same as {@link #configuredPaidModels()} but for the free-tier cascade (`js_properties` key {@code gemini_free_models}). */
    public List<String> configuredFreeModels() {
        return modelsFromCsv(FREE_MODELS_KEY);
    }

    private List<String> modelsFromCsv(String key) {
        return jsPropertyManager.findById(key).map(JsProperty::getValue).stream()
                .flatMap(csv -> Arrays.stream(csv.split(",")))
                .map(String::trim)
                .filter(m -> !m.isEmpty())
                .map(m -> m.startsWith("models/") ? m.substring("models/".length()) : m)
                .toList();
    }

    /**
     * The whole cascade this engine steps through on a call: every free-tier model
     * (heaviest&rarr;lightest) followed by every paid-tier model (heaviest&rarr;lightest) — see class
     * Javadoc. A model's tier (and therefore which key/interval/max-attempts apply) is decided by
     * {@link #isFreeModel(String)}.
     */
    @Override
    protected List<String> configuredModels() {
        List<String> combined = new ArrayList<>(configuredFreeModels());
        combined.addAll(paidCascadeModels());
        return combined;
    }

    /**
     * The paid segment of {@link #configuredModels()} — {@link #configuredPaidModels()} with
     * {@link #PAID_DUPLICATE_SUFFIX} applied to any entry that collides with a free-tier model name.
     * Exposed (not just inlined into {@link #configuredModels()}) so `/llm-config` can look up the
     * paid tier's own lanes by the same disambiguated names the cascade actually used.
     */
    public List<String> paidCascadeModels() {
        List<String> free = configuredFreeModels();
        return configuredPaidModels().stream()
                .map(model -> free.contains(model) ? model + PAID_DUPLICATE_SUFFIX : model)
                .toList();
    }

    /** {@code true} if {@code model} (as {@link #configuredModels()} returns it, i.e. possibly {@link #PAID_DUPLICATE_SUFFIX}-tagged) was selected into the free-tier cascade rather than the paid one. */
    private boolean isFreeModel(String model) {
        return configuredFreeModels().contains(model);
    }

    /**
     * Resolves a model-override's bare model name (or blank, meaning "no override, use the default
     * cascade start") to the cascade entry that forces the PAID tier — for callers with a "use only
     * paid model" toggle (e.g. {@code LinkedinChatReplyService}) that must never start on the free key,
     * even though the bare name alone would otherwise resolve {@link LLMAbstractEngine#runCascade} onto
     * the free lane first whenever the same name is also configured there (see class Javadoc). Returns
     * the plain name unchanged when it's paid-only already, the {@link #PAID_DUPLICATE_SUFFIX}-tagged
     * duplicate when it collides with a free-tier name, or — when {@code preferredModel} is blank or
     * isn't actually configured in the paid tier — the heaviest configured paid model. Returns
     * {@code preferredModel} unchanged if no paid model is configured at all, so the normal "not
     * currently configured"/"no model configured" handling in {@code runCascade} still applies instead
     * of silently falling back to the free tier.
     *
     * <p>Note: {@code runCascade}'s existing last-resort "probe the heaviest model once" safety net,
     * which only kicks in once every model in the starting segment has failed its full retry budget,
     * can still land on a free-tier model in that rare all-paid-models-exhausted case — the same safety
     * net every other caller relies on, not something this method special-cases away.
     */
    public String paidOnlyStartModel(String preferredModel) {
        List<String> paid = paidCascadeModels();
        if (paid.isEmpty()) {
            return preferredModel;
        }
        if (preferredModel != null && !preferredModel.isBlank()) {
            String forced = configuredFreeModels().contains(preferredModel) ? preferredModel + PAID_DUPLICATE_SUFFIX : preferredModel;
            if (paid.contains(forced)) {
                return forced;
            }
        }
        return paid.get(0);
    }

    /** Strips {@link #PAID_DUPLICATE_SUFFIX} (a no-op if absent) — the real model name Google's API expects. */
    private String stripTierSuffix(String model) {
        return model.endsWith(PAID_DUPLICATE_SUFFIX)
                ? model.substring(0, model.length() - PAID_DUPLICATE_SUFFIX.length())
                : model;
    }

    /** {@code generateContent}'s {@code generationConfig} object — only the fields {@link SamplingOptions} actually set, so a caller pinning just a temperature doesn't also force an arbitrary seed. */
    private static Map<String, Object> generationConfigPayload(SamplingOptions options) {
        Map<String, Object> payload = new HashMap<>();
        if (options.temperature() != null) payload.put("temperature", options.temperature());
        if (options.seed() != null) payload.put("seed", options.seed());
        return payload;
    }

    /** Public mirror of {@link #configuredModels()} — the Android sync endpoint needs the same stripped cascade to call Gemini's {@code generateContent} directly from the phone. */
    public List<String> publicConfiguredModels() {
        return configuredModels();
    }

    /**
     * Maps each {@link ConversationTurn} directly onto Gemini's native {@code contents[].role} —
     * {@code "model"} for a turn the model itself produced earlier in the conversation, {@code "user"}
     * for everything else — instead of flattening the conversation into one text blob. A single-turn
     * list (every one-shot caller) produces exactly the same request shape as before.
     */
    @SuppressWarnings("unchecked")
    @Override
    protected Map<String, Object> callModel(String model, List<ConversationTurn> turns, SamplingOptions options) throws Exception {
        String apiKey = isFreeModel(model) ? currentFreeApiKey() : currentApiKey();
        String url = "https://generativelanguage.googleapis.com/v1beta/models/"
                + stripTierSuffix(model) + ":generateContent?key=" + apiKey;
        List<Map<String, Object>> contents = turns.stream()
                .map(t -> Map.<String, Object>of(
                        "role", t.role() == ConversationTurn.Role.MODEL ? "model" : "user",
                        "parts", List.of(Map.of("text", t.text()))))
                .toList();
        Map<String, Object> requestBody = options == null
                ? Map.of("contents", contents)
                : Map.of("contents", contents, "generationConfig", generationConfigPayload(options));
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return restTemplate.postForObject(url, new HttpEntity<>(requestBody, headers), Map.class);
    }

    /**
     * Concatenates every non-thought text part instead of blindly trusting {@code parts[0]} — the
     * 2.5/3.x model families think by default, and Google can return that internal reasoning as
     * leading parts marked {@code "thought": true} ahead of the real answer. Reading only the first
     * part risks returning that raw reasoning trace (garbled, code-switched, unrelated to the prompt —
     * exactly what showed up as a FB Groups post's "translation") instead of the actual response.
     * {@code finishReason} is logged (not enforced) so a MAX_TOKENS cutoff mid-thought is visible in
     * the logs instead of silently handing back an empty or partial answer.
     */
    @SuppressWarnings("unchecked")
    @Override
    protected String extractText(Map<String, Object> response) {
        var candidates = (List<Map<String, Object>>) response.get("candidates");
        var candidate = candidates.get(0);
        var content = (Map<String, Object>) candidate.get("content");
        var parts = (List<Map<String, Object>>) content.get("parts");
        String finishReason = String.valueOf(candidate.get("finishReason"));
        if (!"STOP".equals(finishReason) && !"null".equals(finishReason)) {
            log.warn("Gemini: candidate finished with reason {} instead of STOP — response may be truncated/incomplete.", finishReason);
        }
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> part : parts) {
            if (Boolean.TRUE.equals(part.get("thought"))) continue;
            Object text = part.get("text");
            if (text != null) sb.append(text);
        }
        return sb.toString();
    }

    @Override
    public String getEmbeddingModelId() {
        return jsPropertyManager.findById(EMBEDDING_MODEL_KEY).map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(DEFAULT_EMBEDDING_MODEL);
    }

    /** Prefers the paid key (no free-tier embedding quota is tracked separately) but falls back to the free key when only that one is configured. */
    @Override
    @SuppressWarnings("unchecked")
    public float[] embed(String text) throws Exception {
        String apiKey = !currentApiKey().isBlank() ? currentApiKey() : currentFreeApiKey();
        String model = getEmbeddingModelId();
        String url = "https://generativelanguage.googleapis.com/v1beta/models/" + model + ":embedContent?key=" + apiKey;
        Map<String, Object> requestBody = Map.of(
                "content", Map.of("parts", List.of(Map.of("text", text))),
                "outputDimensionality", EMBEDDING_OUTPUT_DIM);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        Map<String, Object> response = restTemplate.postForObject(url, new HttpEntity<>(requestBody, headers), Map.class);
        var embedding = response == null ? null : (Map<String, Object>) response.get("embedding");
        var values = embedding == null ? null : (List<Double>) embedding.get("values");
        if (values == null || values.isEmpty()) {
            throw new IllegalStateException("Gemini returned no embedding for model " + model);
        }
        float[] vector = new float[values.size()];
        for (int i = 0; i < values.size(); i++) {
            vector[i] = values.get(i).floatValue();
        }
        return vector;
    }

    /**
     * Everything worth retrying/stepping down for: a 429 quota error, a 503 ("high demand, try
     * again later"), a 404 (model retired/renamed by Google — no point retrying that same model,
     * but the cascade should still fall through to the next configured one), or a connect/read
     * timeout — all typically transient or model-specific, unlike a genuinely exhausted quota.
     */
    @Override
    protected boolean isRetryable(Throwable e) {
        return isQuotaExceeded(e) || isServiceUnavailable(e) || isModelNotFound(e) || isTimeout(e);
    }

    private boolean isQuotaExceeded(Throwable e) {
        return e instanceof HttpStatusCodeException httpEx && httpEx.getStatusCode().value() == 429;
    }

    private boolean isServiceUnavailable(Throwable e) {
        return e instanceof HttpStatusCodeException httpEx && httpEx.getStatusCode().value() == 503;
    }

    /** A model Google has retired/renamed (e.g. "is no longer available to new users") returns 404 from generateContent — not worth retrying on the same model, but shouldn't kill the whole cascade either. */
    private boolean isModelNotFound(Throwable e) {
        return e instanceof HttpStatusCodeException httpEx && httpEx.getStatusCode().value() == 404;
    }

    @Override
    protected void onModelFailed(String model, Throwable e) {
        if (isModelNotFound(e)) {
            markModelUnavailable(model);
        }
    }

    @Override
    protected void onModelSucceeded(String model) {
        unmarkModelUnavailable(model);
    }

    /** Union of both tiers' unavailable-model lists — used by `/llm-config`'s status banner, which doesn't distinguish tiers. */
    @Override
    public List<String> unavailableModels() {
        List<String> combined = new ArrayList<>(unavailableModelsFromCsv(UNAVAILABLE_MODELS_KEY));
        combined.addAll(unavailableModelsFromCsv(FREE_UNAVAILABLE_MODELS_KEY));
        return combined;
    }

    /** Paid-tier unavailable models only — `/llm-config`'s paid model picker only needs to flag its own models. */
    public List<String> unavailablePaidModels() {
        return unavailableModelsFromCsv(UNAVAILABLE_MODELS_KEY);
    }

    /** Free-tier unavailable models only — `/llm-config`'s free model picker only needs to flag its own models. */
    public List<String> unavailableFreeModels() {
        return unavailableModelsFromCsv(FREE_UNAVAILABLE_MODELS_KEY);
    }

    private List<String> unavailableModelsFromCsv(String key) {
        return jsPropertyManager.findById(key).map(JsProperty::getValue).stream()
                .flatMap(csv -> Arrays.stream(csv.split(",")))
                .map(String::trim)
                .filter(m -> !m.isEmpty())
                .toList();
    }

    /** {@code model} arrives stripped (see {@link #configuredModels()}) — re-add the {@code models/} prefix so this matches the exact strings {@link #MODELS_KEY}/{@link #VERIFIED_MODELS_KEY} (or their free-tier counterparts) use, which is what the `/llm-config` picker compares against. */
    private void markModelUnavailable(String model) {
        String key = isFreeModel(model) ? FREE_UNAVAILABLE_MODELS_KEY : UNAVAILABLE_MODELS_KEY;
        String prefixed = "models/" + stripTierSuffix(model);
        List<String> current = unavailableModelsFromCsv(key);
        if (!current.contains(prefixed)) {
            List<String> updated = new ArrayList<>(current);
            updated.add(prefixed);
            jsPropertyManager.save(new JsProperty(key, String.join(",", updated)));
        }
    }

    private void unmarkModelUnavailable(String model) {
        String key = isFreeModel(model) ? FREE_UNAVAILABLE_MODELS_KEY : UNAVAILABLE_MODELS_KEY;
        String prefixed = "models/" + stripTierSuffix(model);
        List<String> current = unavailableModelsFromCsv(key);
        if (current.contains(prefixed)) {
            List<String> updated = current.stream().filter(m -> !m.equals(prefixed)).toList();
            jsPropertyManager.save(new JsProperty(key, String.join(",", updated)));
        }
    }

    private boolean isTimeout(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.net.SocketTimeoutException) return true;
        }
        return false;
    }

    /** Categorizes a retryable failure for display next to the effective interval on `/llm-config`, instead of the raw (often large, JSON) response body {@link LLMAbstractEngine}'s default would show. */
    @Override
    protected String describeFailure(Throwable e) {
        if (isQuotaExceeded(e)) return "429 quota exceeded";
        if (isServiceUnavailable(e)) return "503 model overloaded";
        if (isModelNotFound(e)) return "404 model not found";
        if (isTimeout(e)) return "connect/read timeout";
        return super.describeFailure(e);
    }

    /**
     * A genuine 429 from a free-tier model means that free key's quota is exhausted for real — no
     * point retrying the same free model or stepping down through the remaining free models, so jump
     * straight to the first configured paid model on the very next attempt. Extended the same way for
     * two other signs the free endpoint isn't going to answer any time soon: a 503 ("high demand, try
     * again later") on the very first attempt, since Google reports that when it's genuinely
     * overloaded rather than as a rare blip, and a connect/read timeout that repeats twice in a row
     * ({@code consecutiveSameReasonFailures >= 2}) — a single timeout can be an ordinary network
     * hiccup, but two straight means the free endpoint itself is unreachable. Paid-tier failures (and
     * any free-tier failure once no paid model is configured) fall through to the normal per-model
     * retry/step-down/final-probe handling, same as before.
     *
     * <p>The jump target is the first index of the paid segment ({@code models} is always the free
     * segment followed by the paid one, see {@link #configuredModels()}) rather than
     * {@code models.indexOf(...)} on a raw paid model name: when a model name is configured in both
     * tiers, {@code indexOf} would find the earlier free-tier occurrence instead of the intended paid
     * one, silently routing the "jump to paid" retry back through the free key/lane/backoff it was
     * meant to escape.
     *
     * <p>A 404 ({@link #isModelNotFound}) always forces an immediate jump to the very next model in
     * the cascade, regardless of tier: Google has retired/renamed the model, so retrying it in place
     * (the normal per-model backoff/step-down path) can never succeed and would otherwise burn up to
     * {@link #getMaxAttemptsPerModel} attempts doubling up to {@code MAX_BACKOFF_SECS} (5 hours) each,
     * on a single-threaded lane that every other queued request is blocked behind. Falls through to
     * the normal handling only once already on the last configured model (nothing left to jump to).
     */
    @Override
    protected int forceLevelOnFailure(String model, Throwable e, List<String> models, int currentLevel,
                                       int consecutiveSameReasonFailures) {
        if (isModelNotFound(e) && currentLevel + 1 < models.size()) {
            return currentLevel + 1;
        }
        if (isFreeModel(model)) {
            boolean freeEndpointLooksDown = isQuotaExceeded(e)
                    || isServiceUnavailable(e)
                    || (isTimeout(e) && consecutiveSameReasonFailures >= 2);
            if (freeEndpointLooksDown) {
                int firstPaidIndex = configuredFreeModels().size();
                if (firstPaidIndex < models.size()) {
                    return firstPaidIndex;
                }
            }
        }
        return super.forceLevelOnFailure(model, e, models, currentLevel, consecutiveSameReasonFailures);
    }

    /** Paid-tier base interval — shares it with {@link RateLimiterService}'s translate/verify-key lane, same as before the free tier existed. */
    @Override
    public long getIntervalSecs() {
        return longProperty(RateLimiterService.RATE_LIMIT_INTERVAL_SECS_KEY, RateLimiterService.DEFAULT_INTERVAL_SECS);
    }

    /** Free-tier models pace on their own configured interval instead of the paid one; paid-tier models are unaffected (delegates to {@link #getIntervalSecs()}). */
    @Override
    public long getIntervalSecs(String model) {
        return isFreeModel(model) ? longProperty(FREE_RATE_LIMIT_INTERVAL_SECS_KEY, FREE_DEFAULT_INTERVAL_SECS) : getIntervalSecs();
    }

    /** Paid-tier base max-attempts — shares {@code gemini_quota_max_attempts} with {@link RateLimiterService}'s translate/verify-key lane, same reasoning as {@link #getIntervalSecs()}. */
    @Override
    protected long getMaxAttemptsPerModel() {
        return longProperty(RateLimiterService.QUOTA_MAX_ATTEMPTS_KEY, RateLimiterService.DEFAULT_QUOTA_MAX_ATTEMPTS);
    }

    /** Free-tier models use their own configured max-attempts instead of the paid one; paid-tier models are unaffected (delegates to {@link #getMaxAttemptsPerModel()}). */
    @Override
    protected long getMaxAttemptsPerModel(String model) {
        return isFreeModel(model) ? longProperty(FREE_QUOTA_MAX_ATTEMPTS_KEY, FREE_DEFAULT_QUOTA_MAX_ATTEMPTS) : getMaxAttemptsPerModel();
    }

    /** How long, once the WHOLE combined free+paid cascade (plus final probe) has failed on a genuine quota error, new work is refused — see class Javadoc. */
    public long getAllModelsExhaustedWaitHours() {
        return longProperty(ALL_MODELS_EXHAUSTED_WAIT_HOURS_KEY, DEFAULT_ALL_MODELS_EXHAUSTED_WAIT_HOURS);
    }

    private long longProperty(String key, long defaultValue) {
        return jsPropertyManager.findById(key)
                .map(JsProperty::getValue)
                .map(value -> {
                    try {
                        long parsed = Long.parseLong(value.trim());
                        return parsed > 0 ? parsed : defaultValue;
                    } catch (NumberFormatException e) {
                        return defaultValue;
                    }
                })
                .orElse(defaultValue);
    }

    /**
     * {@code true} while in the post-exhaustion cooldown window set by {@link #onAllModelsExhausted}
     * (persisted, survives a restart). {@code CvMatchService} refuses new work and its worker leaves
     * already-queued rows untouched while this holds.
     */
    @Override
    public boolean isQuotaExhausted() {
        return System.currentTimeMillis() < getQuotaExhaustedUntilMillis();
    }

    @Override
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

    /**
     * The heavy&rarr;light sweep plus final probe on the heaviest model all failed. For a genuine
     * 429 (quota), the whole configured set is considered quota-exhausted for
     * {@link #getAllModelsExhaustedWaitHours()} hours — persisted so {@code CvMatchService} stops
     * attempting new work until it passes. For a 503/timeout, that cooldown is deliberately not
     * recorded (it isn't a quota problem) — this single job's call just fails.
     */
    @Override
    protected void onAllModelsExhausted(Throwable finalError) {
        if (isQuotaExceeded(finalError)) {
            long until = System.currentTimeMillis() + getAllModelsExhaustedWaitHours() * 3600_000L;
            jsPropertyManager.save(new JsProperty(QUOTA_EXHAUSTED_UNTIL_KEY, String.valueOf(until)));
        }
    }
}

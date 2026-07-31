package com.jobsearcher.service.llm;

import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.service.RateLimiterService;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Gemini {@link LLMAbstractEngine}: builds the {@code generateContent} request/URL, and records an
 * hours-long cooldown ({@link #isQuotaExhausted()}) once the full heavy&rarr;light cascade plus
 * final probe all fail on a genuine 429 — see {@link #onAllModelsExhausted}. Settings are read fresh
 * from `js_properties` on every call so a key/model/rate-limit change saved on `/llm-config` applies
 * immediately, including mid-retry.
 */
@Service
public class LLMGeminiEngine extends LLMAbstractEngine {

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
        return !currentApiKey().isBlank() && !configuredModels().isEmpty();
    }

    /** Reads the current Gemini API key fresh from `js_properties` — never cached, so a key rotated on `/llm-config` applies to the very next call, including a retry mid backoff. */
    public String currentApiKey() {
        return jsPropertyManager.findById(API_KEY_KEY).map(JsProperty::getValue).orElse("");
    }

    /**
     * The model cascade chosen on `/llm-config` (`js_properties` key {@code gemini_models},
     * comma-separated, heaviest first). The models.list response's `name` field is already prefixed
     * ("models/gemini-2.5-flash") — strip it before rebuilding the generateContent URL.
     */
    @Override
    protected List<String> configuredModels() {
        return jsPropertyManager.findById(MODELS_KEY).map(JsProperty::getValue).stream()
                .flatMap(csv -> Arrays.stream(csv.split(",")))
                .map(String::trim)
                .filter(m -> !m.isEmpty())
                .map(m -> m.startsWith("models/") ? m.substring("models/".length()) : m)
                .toList();
    }

    /** Public mirror of {@link #configuredModels()} — the Android sync endpoint needs the same stripped cascade to call Gemini's {@code generateContent} directly from the phone. */
    public List<String> publicConfiguredModels() {
        return configuredModels();
    }

    @SuppressWarnings("unchecked")
    @Override
    protected Map<String, Object> callModel(String model, String prompt) throws Exception {
        String url = "https://generativelanguage.googleapis.com/v1beta/models/"
                + model + ":generateContent?key=" + currentApiKey();
        Map<String, Object> requestBody = Map.of(
                "contents", List.of(Map.of("parts", List.of(Map.of("text", prompt))))
        );
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return restTemplate.postForObject(url, new HttpEntity<>(requestBody, headers), Map.class);
    }

    @SuppressWarnings("unchecked")
    @Override
    protected String extractText(Map<String, Object> response) {
        var candidates = (List<Map<String, Object>>) response.get("candidates");
        var content = (Map<String, Object>) candidates.get(0).get("content");
        var parts = (List<Map<String, Object>>) content.get("parts");
        return (String) parts.get(0).get("text");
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

    @Override
    public List<String> unavailableModels() {
        return jsPropertyManager.findById(UNAVAILABLE_MODELS_KEY).map(JsProperty::getValue).stream()
                .flatMap(csv -> Arrays.stream(csv.split(",")))
                .map(String::trim)
                .filter(m -> !m.isEmpty())
                .toList();
    }

    /** {@code model} arrives stripped (see {@link #configuredModels()}) — re-add the {@code models/} prefix so this matches the exact strings {@link #MODELS_KEY}/{@link #VERIFIED_MODELS_KEY} use, which is what the `/llm-config` picker compares against. */
    private void markModelUnavailable(String model) {
        String prefixed = "models/" + model;
        List<String> current = unavailableModels();
        if (!current.contains(prefixed)) {
            List<String> updated = new ArrayList<>(current);
            updated.add(prefixed);
            jsPropertyManager.save(new JsProperty(UNAVAILABLE_MODELS_KEY, String.join(",", updated)));
        }
    }

    private void unmarkModelUnavailable(String model) {
        String prefixed = "models/" + model;
        List<String> current = unavailableModels();
        if (current.contains(prefixed)) {
            List<String> updated = current.stream().filter(m -> !m.equals(prefixed)).toList();
            jsPropertyManager.save(new JsProperty(UNAVAILABLE_MODELS_KEY, String.join(",", updated)));
        }
    }

    private boolean isTimeout(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.net.SocketTimeoutException) return true;
        }
        return false;
    }

    /** Shares the base interval setting with {@link RateLimiterService}'s translate/verify-key lane — one `js_properties` value governs the whole Gemini key regardless of which lane is calling. */
    @Override
    public long getIntervalSecs() {
        return longProperty(RateLimiterService.RATE_LIMIT_INTERVAL_SECS_KEY, RateLimiterService.DEFAULT_INTERVAL_SECS);
    }

    /** Shares {@code gemini_quota_max_attempts} with {@link RateLimiterService}'s translate/verify-key lane, same reasoning as {@link #getIntervalSecs()}. */
    @Override
    protected long getMaxAttemptsPerModel() {
        return longProperty(RateLimiterService.QUOTA_MAX_ATTEMPTS_KEY, RateLimiterService.DEFAULT_QUOTA_MAX_ATTEMPTS);
    }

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

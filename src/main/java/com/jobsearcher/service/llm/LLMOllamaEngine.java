package com.jobsearcher.service.llm;

import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.JsProperty;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Ollama {@link LLMAbstractEngine} — talks to a locally-running {@code ollama serve} instance via
 * {@code POST /api/generate}. Unlike Gemini there's no real "quota": a failure is either the daemon
 * being unreachable/still loading a model into memory (worth a short retry) or a genuine error
 * (not worth retrying), so {@link #onAllModelsExhausted} is left at the base class's log-only
 * default and {@link #isQuotaExhausted()} always reports {@code false} — a stuck local instance
 * should never block new CV-match work for hours the way a real Gemini quota does.
 *
 * <p>Local inference can run far longer than Gemini's call latency, especially on CPU, so this
 * engine reads its own configurable timeout ({@code ollama_timeout_secs}) and builds a dedicated
 * {@link RestTemplate} per call with it, rather than sharing the app's default
 * {@code RestTemplate} bean (tuned for Gemini/scraper calls — see {@code RestTemplateConfig}).
 */
@Service
public class LLMOllamaEngine extends LLMAbstractEngine {

    public static final String BASE_URL_KEY = "ollama_base_url";
    public static final String DEFAULT_BASE_URL = "http://localhost:11434";
    public static final String MODELS_KEY = "ollama_models";
    /** Full model catalog from the last successful "Verify" (CSV, sorted) — separate from {@link #MODELS_KEY}'s chosen/ordered subset, so the picker can be re-shown without re-verifying. */
    public static final String VERIFIED_MODELS_KEY = "ollama_verified_models";
    public static final String INTERVAL_SECS_KEY = "ollama_rate_limit_interval_secs";
    public static final long DEFAULT_INTERVAL_SECS = 2L;
    public static final String MAX_ATTEMPTS_KEY = "ollama_max_attempts";
    public static final long DEFAULT_MAX_ATTEMPTS = 3L;
    public static final String TIMEOUT_SECS_KEY = "ollama_timeout_secs";
    public static final long DEFAULT_TIMEOUT_SECS = 120L;

    public static final String EMBEDDING_MODEL_KEY = "ollama_embedding_model";
    public static final String DEFAULT_EMBEDDING_MODEL = "nomic-embed-text";

    public LLMOllamaEngine(JsPropertyManager jsPropertyManager) {
        super(jsPropertyManager);
    }

    @Override
    public LlmProvider getProviderId() {
        return LlmProvider.OLLAMA;
    }

    @Override
    public boolean isConfigured() {
        return !currentBaseUrl().isBlank() && !configuredModels().isEmpty();
    }

    public String currentBaseUrl() {
        return jsPropertyManager.findById(BASE_URL_KEY).map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(DEFAULT_BASE_URL);
    }

    /** Cascade order (`js_properties` key {@code ollama_models}, comma-separated) — same "heaviest first" convention as Gemini, though stepping down here just means trying another locally-installed model. */
    @Override
    protected List<String> configuredModels() {
        return jsPropertyManager.findById(MODELS_KEY).map(JsProperty::getValue).stream()
                .flatMap(csv -> Arrays.stream(csv.split(",")))
                .map(String::trim)
                .filter(m -> !m.isEmpty())
                .toList();
    }

    /**
     * {@code /api/generate} has no multi-turn equivalent, so a multi-turn conversation is flattened
     * into one prompt string via {@link #flattenTurns} — a single-turn list (every one-shot caller,
     * plus this is also this app's stateless-per-vacancy-scoring-call convention, deliberately kept
     * that way) round-trips to exactly the same request as before.
     */
    @Override
    protected Map<String, Object> callModel(String model, List<ConversationTurn> turns, SamplingOptions options) throws Exception {
        String url = currentBaseUrl() + "/api/generate";
        String prompt = flattenTurns(turns);
        Map<String, Object> requestBody = new HashMap<>(promptRequestsJson(prompt)
                ? Map.of("model", model, "prompt", prompt, "stream", false, "format", "json")
                : Map.of("model", model, "prompt", prompt, "stream", false));
        if (options != null) {
            requestBody.put("options", samplingOptionsPayload(options));
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return timeoutAwareRestTemplate().postForObject(url, new HttpEntity<>(requestBody, headers), Map.class);
    }

    /**
     * Ollama's {@code format: "json"} is a hard structured-output constraint, not a hint — forcing it
     * unconditionally made every call (including plain-text callers like the FB post summarizer,
     * {@link com.jobsearcher.service.FacebookPostSummaryService}) come back JSON-wrapped instead of
     * the bare text the caller asked for. Every prompt that actually wants JSON already carries an
     * explicit "respond ONLY ... JSON" instruction (see the {@code *_prompt} entries in
     * {@code default-values.yml}), so that instruction doubles as the signal for whether to set the
     * constraint, instead of threading a flag through every {@code submit*} call site. Requiring
     * "ONLY" near "JSON" (rather than a bare "JSON" substring) also keeps a stray mention of the word
     * inside untrusted appended content — e.g. an FB post about a "JSON API" job — from tripping it.
     */
    private static final Pattern JSON_INSTRUCTION = Pattern.compile("(?i)\\bONLY\\b[^.\\n]{0,40}\\bJSON\\b");

    private static boolean promptRequestsJson(String prompt) {
        return JSON_INSTRUCTION.matcher(prompt).find();
    }

    /** {@code /api/generate}'s {@code options} object — only the fields {@link SamplingOptions} actually set, so a caller pinning just a temperature doesn't also force an arbitrary seed. */
    private static Map<String, Object> samplingOptionsPayload(SamplingOptions options) {
        Map<String, Object> payload = new HashMap<>();
        if (options.temperature() != null) payload.put("temperature", options.temperature());
        if (options.seed() != null) payload.put("seed", options.seed());
        return payload;
    }

    @Override
    protected String extractText(Map<String, Object> response) {
        return response == null || response.get("response") == null ? "" : String.valueOf(response.get("response"));
    }

    @Override
    public String getEmbeddingModelId() {
        return jsPropertyManager.findById(EMBEDDING_MODEL_KEY).map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(DEFAULT_EMBEDDING_MODEL);
    }

    @Override
    @SuppressWarnings("unchecked")
    public float[] embed(String text) throws Exception {
        String url = currentBaseUrl() + "/api/embeddings";
        Map<String, Object> requestBody = Map.of("model", getEmbeddingModelId(), "prompt", text);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        Map<String, Object> response = timeoutAwareRestTemplate()
                .postForObject(url, new HttpEntity<>(requestBody, headers), Map.class);
        List<Double> values = response == null ? null : (List<Double>) response.get("embedding");
        if (values == null || values.isEmpty()) {
            throw new IllegalStateException("Ollama returned no embedding for model " + getEmbeddingModelId());
        }
        float[] vector = new float[values.size()];
        for (int i = 0; i < values.size(); i++) {
            vector[i] = values.get(i).floatValue();
        }
        return vector;
    }

    /** A connection failure/timeout (daemon down, or a model still loading into memory) or a 500 ("model is currently loading") — worth a short retry, unlike a genuine 4xx request error. */
    @Override
    protected boolean isRetryable(Throwable e) {
        return e instanceof ResourceAccessException
                || (e instanceof RestClientResponseException rex && rex.getStatusCode().value() == 500);
    }

    @Override
    public long getIntervalSecs() {
        return longProperty(INTERVAL_SECS_KEY, DEFAULT_INTERVAL_SECS);
    }

    @Override
    protected long getMaxAttemptsPerModel() {
        return longProperty(MAX_ATTEMPTS_KEY, DEFAULT_MAX_ATTEMPTS);
    }

    public long getTimeoutSecs() {
        return longProperty(TIMEOUT_SECS_KEY, DEFAULT_TIMEOUT_SECS);
    }

    private RestTemplate timeoutAwareRestTemplate() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        int timeoutMs = (int) (getTimeoutSecs() * 1000L);
        factory.setConnectTimeout(timeoutMs);
        factory.setReadTimeout(timeoutMs);
        return new RestTemplate(factory);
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
}

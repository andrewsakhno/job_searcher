package com.jobsearcher.service.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.JsProperty;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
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
 * {@link RestTemplate}/{@link HttpClient} per call with it, rather than sharing the app's default
 * {@code RestTemplate} bean (tuned for Gemini/scraper calls — see {@code RestTemplateConfig}).
 *
 * <p>{@code /api/generate} is called with {@code stream: true} and consumed incrementally
 * ({@link #consumeGenerateStream}) rather than buffered, specifically so that a timed-out call can
 * be aborted by closing the response {@link InputStream} — a real incident showed that with a
 * buffered ({@code stream: false}) call, llama-server never notices a client-side timeout (nothing
 * was ever written to the socket for it to see a broken pipe on), so a generation that never emits
 * a stop token keeps holding the model's single request slot indefinitely even after the Java side
 * has given up and moved on, backing up every other request behind it.
 */
@Service
public class LLMOllamaEngine extends LLMAbstractEngine {

    public static final String BASE_URL_KEY = "ollama_base_url";
    public static final String MODELS_KEY = "ollama_models";
    /** Full model catalog from the last successful "Verify" (CSV, sorted) — separate from {@link #MODELS_KEY}'s chosen/ordered subset, so the picker can be re-shown without re-verifying. */
    public static final String VERIFIED_MODELS_KEY = "ollama_verified_models";
    public static final String INTERVAL_SECS_KEY = "ollama_rate_limit_interval_secs";
    public static final long DEFAULT_INTERVAL_SECS = 2L;
    public static final String MAX_ATTEMPTS_KEY = "ollama_max_attempts";
    public static final long DEFAULT_MAX_ATTEMPTS = 3L;
    public static final String TIMEOUT_SECS_KEY = "ollama_timeout_secs";
    public static final long DEFAULT_TIMEOUT_SECS = 120L;

    /**
     * Ceiling on generated tokens ({@code num_predict}), applied to every call regardless of
     * whether a caller passes {@link SamplingOptions}. Intended to stop a prompt the model doesn't
     * naturally terminate for (e.g. no stop token matched under the server's chat template) from
     * decoding forever — but a real incident showed llama-server can keep decoding well past this
     * value once it starts context-shifting (discarding old context to keep going instead of
     * stopping), so this alone is not a reliable ceiling. {@link #getTimeoutSecs()} plus the
     * streaming abort in {@link #consumeGenerateStream} is the actual backstop — see the class
     * javadoc.
     */
    public static final String NUM_PREDICT_KEY = "ollama_num_predict";
    public static final long DEFAULT_NUM_PREDICT = 1024L;

    public static final String EMBEDDING_MODEL_KEY = "ollama_embedding_model";
    public static final String DEFAULT_EMBEDDING_MODEL = "nomic-embed-text";

    private final ObjectMapper objectMapper;

    /** Fallback used only when the {@code ollama_base_url} js_properties row is unset — see {@code job-searcher.ollama.base-url} in application.yml. */
    @Value("${job-searcher.ollama.base-url:http://localhost:11434}")
    private String defaultBaseUrl;

    /** Runs the blocking send-and-read-stream call for {@link #callModel} off-thread so it can be bounded by {@link Future#get(long, TimeUnit)} independently of the HTTP client's own timeouts. */
    private final ExecutorService streamExecutor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "ollama-stream-reader");
        t.setDaemon(true);
        return t;
    });

    public LLMOllamaEngine(JsPropertyManager jsPropertyManager, ObjectMapper objectMapper) {
        super(jsPropertyManager);
        this.objectMapper = objectMapper;
    }

    @PreDestroy
    public void shutdownStreamExecutor() {
        streamExecutor.shutdownNow();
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
                .orElse(defaultBaseUrl);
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
     *
     * <p>Called with {@code stream: true} — see the class javadoc for why. The blocking send/read is
     * run on {@link #streamExecutor} and bounded by {@link #getTimeoutSecs()} as a single overall
     * wall-clock budget for the whole call (not a per-chunk gap, unlike {@link #embed}'s
     * {@link RestTemplate} read timeout): on timeout, the in-flight response {@link InputStream} is
     * closed to actually abort the generation server-side, since interrupting the reader thread alone
     * does not unblock a pending {@code InputStream.read()}.
     */
    @Override
    protected Map<String, Object> callModel(String model, List<ConversationTurn> turns, SamplingOptions options) throws Exception {
        String url = currentBaseUrl() + "/api/generate";
        String prompt = flattenTurns(turns);
        Map<String, Object> requestBody = new HashMap<>(promptRequestsJson(prompt)
                ? Map.of("model", model, "prompt", prompt, "stream", true, "format", "json")
                : Map.of("model", model, "prompt", prompt, "stream", true));
        requestBody.put("options", samplingOptionsPayload(options));

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(requestBody)))
                .build();

        AtomicReference<InputStream> bodyRef = new AtomicReference<>();
        Future<Map<String, Object>> future = streamExecutor.submit(() -> consumeGenerateStream(request, bodyRef));
        try {
            return future.get(getTimeoutSecs(), TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            InputStream body = bodyRef.get();
            if (body != null) {
                try {
                    body.close();
                } catch (IOException ignored) {
                    // Best-effort — the point is unblocking llama-server's slot, not this stream's own cleanup.
                }
            }
            future.cancel(true);
            throw new ResourceAccessException("Ollama call to " + model + " exceeded " + getTimeoutSecs()
                    + "s budget; aborted stream to free server slot");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof IOException io) throw new ResourceAccessException(io.getMessage(), io);
            if (cause instanceof Exception ex) throw ex;
            throw e;
        }
    }

    /**
     * Sends {@code request} and reads Ollama's streamed NDJSON response (one {@code {"response": "...", "done": false}}
     * object per line, terminated by a {@code "done": true} object), concatenating each chunk's
     * {@code response} piece into the same {@code {"response": "<full text>"}} shape {@link #extractText}
     * already expects from the old buffered call — so callers/format-handling above this method are
     * unaffected by the switch to streaming. {@code bodyRef} is populated with the response body
     * stream as soon as it's available so {@link #callModel}'s timeout handler can close it early.
     */
    private Map<String, Object> consumeGenerateStream(HttpRequest request, AtomicReference<InputStream> bodyRef) throws IOException, InterruptedException {
        HttpResponse<InputStream> response = timeoutAwareHttpClient().send(request, HttpResponse.BodyHandlers.ofInputStream());
        bodyRef.set(response.body());
        if (response.statusCode() >= 300) {
            byte[] errorBytes = response.body().readAllBytes();
            throw new RestClientResponseException("Ollama returned HTTP " + response.statusCode(),
                    response.statusCode(), "", null, errorBytes, StandardCharsets.UTF_8);
        }
        StringBuilder text = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) continue;
                Map<String, Object> chunk = objectMapper.readValue(line, Map.class);
                Object piece = chunk.get("response");
                if (piece != null) text.append(piece);
                if (Boolean.TRUE.equals(chunk.get("done"))) break;
            }
        }
        return Map.of("response", text.toString());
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

    /**
     * {@code /api/generate}'s {@code options} object. {@code num_predict} is always set (see
     * {@link #NUM_PREDICT_KEY}) regardless of whether the caller passed {@link SamplingOptions};
     * temperature/seed are included only when a caller actually pinned them, so pinning just a
     * temperature doesn't also force an arbitrary seed.
     */
    private Map<String, Object> samplingOptionsPayload(SamplingOptions options) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("num_predict", getNumPredict());
        if (options != null && options.temperature() != null) payload.put("temperature", options.temperature());
        if (options != null && options.seed() != null) payload.put("seed", options.seed());
        return payload;
    }

    public long getNumPredict() {
        return longProperty(NUM_PREDICT_KEY, DEFAULT_NUM_PREDICT);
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

    /** Used only by {@link #embed}, which is unaffected by the streaming/runaway-generation concerns {@link #callModel} handles — kept on the simple buffered client. */
    private RestTemplate timeoutAwareRestTemplate() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        int timeoutMs = (int) (getTimeoutSecs() * 1000L);
        factory.setConnectTimeout(timeoutMs);
        factory.setReadTimeout(timeoutMs);
        return new RestTemplate(factory);
    }

    private HttpClient timeoutAwareHttpClient() {
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(getTimeoutSecs()))
                .build();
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

package com.jobsearcher.web;

import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.service.RateLimiterService;
import com.jobsearcher.service.llm.LLMAbstractEngine;
import com.jobsearcher.service.llm.LLMGeminiEngine;
import com.jobsearcher.service.llm.LLMOllamaEngine;
import com.jobsearcher.service.llm.LlmProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.client.RestTemplate;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * `/llm-config` — one tab per {@link LlmProvider}, each editing that engine's own settings
 * (Gemini: API key + model cascade; Ollama: base URL + model cascade), plus the unified LLM
 * processing queue controls (every request type — CV-match, CV-generate, translate, verify-key —
 * see {@link RateLimiterService}) and the active-provider switch also exposed (in a compact form)
 * on `/vacancies`.
 */
@Controller
public class LlmConfigController {

    private final JsPropertyManager jsPropertyManager;
    private final RestTemplate restTemplate;
    private final RateLimiterService rateLimiterService;

    public LlmConfigController(JsPropertyManager jsPropertyManager, RestTemplate restTemplate,
                                RateLimiterService rateLimiterService) {
        this.jsPropertyManager = jsPropertyManager;
        this.restTemplate = restTemplate;
        this.rateLimiterService = rateLimiterService;
        rateLimiterService.registerHandler(RateLimiterService.RequestType.VERIFY_KEY, this::runVerifyGemini);
    }

    @GetMapping("/llm-config")
    public String llmConfigPage() {
        return "llm-config";
    }

    /** Shared status, independent of which tab is open: active provider, its queue/cooldown state, and the unified LLM processing queue (every request type). */
    @GetMapping("/api/llm-config/status")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getStatus() {
        LlmProvider active = rateLimiterService.getActiveProvider();
        LLMAbstractEngine activeEngine = rateLimiterService.getEngine();
        List<RateLimiterService.QueueItem> llmQueue = rateLimiterService.queueSnapshot();

        Map<String, Object> response = new HashMap<>();
        response.put("activeProvider", active.name());
        response.put("queueSize", activeEngine.getQueueSize());
        response.put("effectiveIntervalSecs", activeEngine.getEffectiveIntervalSecs());
        response.put("quotaExhausted", activeEngine.isQuotaExhausted());
        response.put("quotaExhaustedUntilMillis", activeEngine.getQuotaExhaustedUntilMillis());
        response.put("llmQueue", llmQueue);
        response.put("llmQueueTotal", llmQueue.size());
        response.put("llmQueuePaused", rateLimiterService.isPaused());
        return ResponseEntity.ok(response);
    }

    /** Pauses/resumes the shared LLM processing queue — every request type (CV-match, CV-generate, translate, verify-key), since they all share one lane and one active engine. */
    @PutMapping("/api/llm-config/queue/paused")
    @ResponseBody
    public ResponseEntity<Void> setQueuePaused(@RequestBody Map<String, Boolean> body) {
        rateLimiterService.setPaused(Boolean.TRUE.equals(body.get("paused")));
        return ResponseEntity.noContent().build();
    }

    /** Stops any further draining and wipes every pending row of every request type (does not affect a computation already in flight). */
    @DeleteMapping("/api/llm-config/queue")
    @ResponseBody
    public ResponseEntity<Void> clearQueue() {
        rateLimiterService.clearQueue();
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/api/llm-config/active")
    @ResponseBody
    public ResponseEntity<Void> setActiveProvider(@RequestBody Map<String, String> body) {
        LlmProvider provider;
        try {
            provider = LlmProvider.valueOf(String.valueOf(body.get("provider")).trim());
        } catch (Exception e) {
            return ResponseEntity.badRequest().build();
        }
        rateLimiterService.setActiveProvider(provider);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/api/llm-config/{provider}")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getConfig(@PathVariable LlmProvider provider) {
        LLMAbstractEngine engine = rateLimiterService.getEngine(provider);
        Map<String, Object> response = new HashMap<>();
        if (provider == LlmProvider.GEMINI) {
            LLMGeminiEngine gemini = (LLMGeminiEngine) engine;
            String apiKey = gemini.currentApiKey();
            boolean hasApiKey = !apiKey.isBlank();
            response.put("hasApiKey", hasApiKey);
            response.put("apiKeyMasked", hasApiKey
                    ? "•".repeat(Math.max(0, apiKey.length() - 4)) + apiKey.substring(Math.max(0, apiKey.length() - 4))
                    : "");
            response.put("models", modelsFromCsv(LLMGeminiEngine.MODELS_KEY));
            response.put("allModelsExhaustedWaitHours", gemini.getAllModelsExhaustedWaitHours());
        } else {
            LLMOllamaEngine ollama = (LLMOllamaEngine) engine;
            response.put("baseUrl", ollama.currentBaseUrl());
            response.put("models", modelsFromCsv(LLMOllamaEngine.MODELS_KEY));
            response.put("timeoutSecs", ollama.getTimeoutSecs());
        }
        response.put("rateLimitIntervalSecs", engine.getIntervalSecs());
        response.put("maxAttempts", engine instanceof LLMGeminiEngine
                ? longProperty(RateLimiterService.QUOTA_MAX_ATTEMPTS_KEY, RateLimiterService.DEFAULT_QUOTA_MAX_ATTEMPTS)
                : longProperty(LLMOllamaEngine.MAX_ATTEMPTS_KEY, LLMOllamaEngine.DEFAULT_MAX_ATTEMPTS));
        response.put("effectiveIntervalSecs", engine.getEffectiveIntervalSecs());
        response.put("isActive", rateLimiterService.getActiveProvider() == provider);
        return ResponseEntity.ok(response);
    }

    @PutMapping("/api/llm-config/{provider}")
    @ResponseBody
    public ResponseEntity<Void> saveConfig(@PathVariable LlmProvider provider, @RequestBody Map<String, Object> body) {
        List<String> models = body.get("models") instanceof List<?> list
                ? list.stream().map(String::valueOf).map(String::trim).filter(m -> !m.isEmpty()).toList()
                : List.of();
        if (models.isEmpty()) return ResponseEntity.badRequest().build();

        if (provider == LlmProvider.GEMINI) {
            String apiKey = String.valueOf(body.getOrDefault("apiKey", "")).trim();
            if (apiKey.isBlank()) return ResponseEntity.badRequest().build();
            jsPropertyManager.save(new JsProperty(LLMGeminiEngine.API_KEY_KEY, apiKey));
            jsPropertyManager.save(new JsProperty(LLMGeminiEngine.MODELS_KEY, String.join(",", models)));
        } else {
            String baseUrl = String.valueOf(body.getOrDefault("baseUrl", "")).trim();
            if (baseUrl.isBlank()) return ResponseEntity.badRequest().build();
            jsPropertyManager.save(new JsProperty(LLMOllamaEngine.BASE_URL_KEY, baseUrl));
            jsPropertyManager.save(new JsProperty(LLMOllamaEngine.MODELS_KEY, String.join(",", models)));
        }
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/api/llm-config/{provider}/verify")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> verify(@PathVariable LlmProvider provider, @RequestBody Map<String, String> body) {
        if (provider == LlmProvider.GEMINI) {
            String apiKey = body.getOrDefault("apiKey", "");
            if (apiKey.isBlank()) {
                return ResponseEntity.badRequest().body(Map.of("error", "API key is empty"));
            }
            String id = rateLimiterService.enqueuePersisted(RateLimiterService.RequestType.VERIFY_KEY, Map.of("apiKey", apiKey));
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("id", id));
        }

        // Ollama is a local instance with no quota/rate-limit concern, so this runs synchronously
        // instead of going through the persisted translate/verify-key queue.
        String baseUrl = body.getOrDefault("baseUrl", "").trim();
        if (baseUrl.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Base URL is empty"));
        }
        try {
            List<String> models = listOllamaModels(baseUrl);
            return ResponseEntity.ok(Map.of("status", "DONE", "models", models));
        } catch (Exception e) {
            return ResponseEntity.ok(Map.of("status", "FAILED", "error", e.getMessage()));
        }
    }

    @GetMapping("/api/llm-config/{provider}/verify/{id}")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> pollVerify(@PathVariable LlmProvider provider, @PathVariable String id) {
        return rateLimiterService.pollResult(id)
                .map(r -> {
                    Map<String, Object> resultBody = new HashMap<>();
                    resultBody.put("status", r.status());
                    if ("DONE".equals(r.status())) {
                        resultBody.putAll(r.result());
                    } else {
                        resultBody.put("error", "Gemini API error: " + r.error());
                    }
                    return ResponseEntity.ok(resultBody);
                })
                .orElse(ResponseEntity.ok(Map.of("status", "PENDING")));
    }

    @PutMapping("/api/llm-config/{provider}/rate-limit")
    @ResponseBody
    public ResponseEntity<?> saveRateLimit(@PathVariable LlmProvider provider, @RequestBody Map<String, Object> body) {
        long intervalSecs;
        long maxAttempts;
        try {
            intervalSecs = positiveLong(body.get("intervalSecs"));
            maxAttempts = positiveLong(body.get("maxAttempts"));
        } catch (NumberFormatException | NullPointerException e) {
            return ResponseEntity.badRequest().body(Map.of("error", "intervalSecs/maxAttempts must be positive numbers"));
        }

        if (provider == LlmProvider.GEMINI) {
            long allModelsExhaustedWaitHours;
            try {
                allModelsExhaustedWaitHours = positiveLong(body.get("allModelsExhaustedWaitHours"));
            } catch (NumberFormatException | NullPointerException e) {
                return ResponseEntity.badRequest().body(Map.of("error", "allModelsExhaustedWaitHours must be a positive number"));
            }
            jsPropertyManager.save(new JsProperty(RateLimiterService.RATE_LIMIT_INTERVAL_SECS_KEY, String.valueOf(intervalSecs)));
            jsPropertyManager.save(new JsProperty(RateLimiterService.QUOTA_MAX_ATTEMPTS_KEY, String.valueOf(maxAttempts)));
            jsPropertyManager.save(new JsProperty(LLMGeminiEngine.ALL_MODELS_EXHAUSTED_WAIT_HOURS_KEY, String.valueOf(allModelsExhaustedWaitHours)));
        } else {
            long timeoutSecs;
            try {
                timeoutSecs = positiveLong(body.get("timeoutSecs"));
            } catch (NumberFormatException | NullPointerException e) {
                return ResponseEntity.badRequest().body(Map.of("error", "timeoutSecs must be a positive number"));
            }
            jsPropertyManager.save(new JsProperty(LLMOllamaEngine.INTERVAL_SECS_KEY, String.valueOf(intervalSecs)));
            jsPropertyManager.save(new JsProperty(LLMOllamaEngine.MAX_ATTEMPTS_KEY, String.valueOf(maxAttempts)));
            jsPropertyManager.save(new JsProperty(LLMOllamaEngine.TIMEOUT_SECS_KEY, String.valueOf(timeoutSecs)));
        }
        return ResponseEntity.noContent().build();
    }

    private long positiveLong(Object value) {
        long parsed = Long.parseLong(String.valueOf(value).trim());
        if (parsed <= 0) throw new NumberFormatException("must be positive");
        return parsed;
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

    private List<String> modelsFromCsv(String key) {
        return jsPropertyManager.findById(key).map(JsProperty::getValue)
                .map(csv -> Arrays.stream(csv.split(",")).map(String::trim).filter(m -> !m.isEmpty()).toList())
                .orElse(List.of());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> runVerifyGemini(Map<String, String> payload) {
        String apiKey = payload.get("apiKey");
        String url = "https://generativelanguage.googleapis.com/v1beta/models?key=" + apiKey;

        Map<String, Object> response = restTemplate.getForObject(url, Map.class);
        List<Map<String, Object>> models = response == null
                ? List.of()
                : (List<Map<String, Object>>) response.getOrDefault("models", List.of());

        List<String> modelNames = models.stream()
                .filter(m -> {
                    List<String> methods = (List<String>) m.getOrDefault("supportedGenerationMethods", List.of());
                    return methods.contains("generateContent");
                })
                .map(m -> (String) m.get("name"))
                .sorted()
                .toList();

        return Map.of("models", modelNames);
    }

    @SuppressWarnings("unchecked")
    private List<String> listOllamaModels(String baseUrl) {
        Map<String, Object> response = restTemplate.getForObject(baseUrl + "/api/tags", Map.class);
        List<Map<String, Object>> models = response == null
                ? List.of()
                : (List<Map<String, Object>>) response.getOrDefault("models", List.of());
        return models.stream().map(m -> (String) m.get("name")).sorted().toList();
    }
}

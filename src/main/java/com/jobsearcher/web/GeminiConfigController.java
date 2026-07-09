package com.jobsearcher.web;

import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.service.CvMatchService;
import com.jobsearcher.service.RateLimiterService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.client.RestTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Controller
public class GeminiConfigController {

    private static final String GEMINI_API_KEY_KEY = "gemini_api_key";
    private static final String GEMINI_MODEL_KEY = "gemini_model";

    private final JsPropertyManager jsPropertyManager;
    private final RestTemplate restTemplate;
    private final RateLimiterService rateLimiterService;
    private final CvMatchService cvMatchService;

    public GeminiConfigController(JsPropertyManager jsPropertyManager, RestTemplate restTemplate,
                                   RateLimiterService rateLimiterService, CvMatchService cvMatchService) {
        this.jsPropertyManager = jsPropertyManager;
        this.restTemplate = restTemplate;
        this.rateLimiterService = rateLimiterService;
        this.cvMatchService = cvMatchService;
        rateLimiterService.registerHandler(RateLimiterService.RequestType.VERIFY_KEY, this::runVerify);
    }

    @GetMapping("/gemini-config")
    public String geminiConfigPage() {
        return "gemini-config";
    }

    @GetMapping("/api/gemini-config")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getConfig() {
        String apiKey = jsPropertyManager.findById(GEMINI_API_KEY_KEY).map(JsProperty::getValue).orElse("");
        String model = jsPropertyManager.findById(GEMINI_MODEL_KEY).map(JsProperty::getValue).orElse("");

        boolean hasApiKey = !apiKey.isBlank();
        String apiKeyMasked = hasApiKey
                ? "•".repeat(Math.max(0, apiKey.length() - 4)) + apiKey.substring(Math.max(0, apiKey.length() - 4))
                : "";

        List<CvMatchService.QueueItem> cvMatchQueue = cvMatchService.queueSnapshot();

        Map<String, Object> response = new HashMap<>();
        response.put("hasApiKey", hasApiKey);
        response.put("apiKeyMasked", apiKeyMasked);
        response.put("model", model);
        response.put("rateLimitIntervalSecs", rateLimiterService.getIntervalSecs());
        response.put("effectiveIntervalSecs", rateLimiterService.getEffectiveIntervalSecs());
        response.put("queueSize", rateLimiterService.getQueueSize());
        response.put("cvMatchQueue", cvMatchQueue);
        response.put("cvMatchQueueTotal", cvMatchQueue.size());
        response.put("cvMatchQueuePaused", cvMatchService.isPaused());
        return ResponseEntity.ok(response);
    }

    @PostMapping("/api/gemini-config/verify")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> verifyToken(@RequestBody Map<String, String> body) {
        String apiKey = body.getOrDefault("apiKey", "");
        if (apiKey.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "API key is empty"));
        }

        String id = rateLimiterService.enqueuePersisted(RateLimiterService.RequestType.VERIFY_KEY, Map.of("apiKey", apiKey));
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("id", id));
    }

    @GetMapping("/api/gemini-config/verify/{id}")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> pollVerify(@PathVariable String id) {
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

    @SuppressWarnings("unchecked")
    private Map<String, Object> runVerify(Map<String, String> payload) {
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

    @PutMapping("/api/gemini-config")
    @ResponseBody
    public ResponseEntity<Void> saveConfig(@RequestBody Map<String, String> body) {
        String apiKey = body.getOrDefault("apiKey", "");
        String model = body.getOrDefault("model", "");
        if (apiKey.isBlank() || model.isBlank()) {
            return ResponseEntity.badRequest().build();
        }

        jsPropertyManager.save(new JsProperty(GEMINI_API_KEY_KEY, apiKey));
        jsPropertyManager.save(new JsProperty(GEMINI_MODEL_KEY, model));
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/api/gemini-config/rate-limit")
    @ResponseBody
    public ResponseEntity<?> saveRateLimit(@RequestBody Map<String, Object> body) {
        long intervalSecs;
        try {
            intervalSecs = Long.parseLong(String.valueOf(body.get("intervalSecs")).trim());
        } catch (NumberFormatException | NullPointerException e) {
            return ResponseEntity.badRequest().body(Map.of("error", "intervalSecs must be a number"));
        }
        if (intervalSecs <= 0) {
            return ResponseEntity.badRequest().body(Map.of("error", "intervalSecs must be positive"));
        }

        jsPropertyManager.save(new JsProperty(RateLimiterService.RATE_LIMIT_INTERVAL_SECS_KEY, String.valueOf(intervalSecs)));
        return ResponseEntity.noContent().build();
    }
}

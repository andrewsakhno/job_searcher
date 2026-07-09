package com.jobsearcher.web;

import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.service.RateLimiterService;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/translate")
public class TranslateController {

    private static final Logger log = LoggerFactory.getLogger(TranslateController.class);

    private final JobSearcherProperties props;
    private final RestTemplate restTemplate;
    private final RateLimiterService rateLimiterService;

    public TranslateController(JobSearcherProperties props, RestTemplate restTemplate, RateLimiterService rateLimiterService) {
        this.props = props;
        this.restTemplate = restTemplate;
        this.rateLimiterService = rateLimiterService;
        rateLimiterService.registerHandler(RateLimiterService.RequestType.TRANSLATE, this::runTranslate);
    }

    @GetMapping("/prompts")
    public List<Map<String, String>> getPrompts() {
        return props.getTranslate().getPrompts().entrySet().stream()
                .map(e -> Map.of("key", e.getKey(), "label", e.getValue().getLabel()))
                .toList();
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> translate(@RequestBody Map<String, String> request) {
        String text = request.get("text");
        String promptKey = request.get("promptKey");

        if (text == null || text.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Text is empty"));
        }

        var translateConfig = props.getTranslate();
        if (translateConfig.getPrompts().get(promptKey) == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "Unknown prompt key: " + promptKey));
        }

        String apiKey = translateConfig.getApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            return ResponseEntity.internalServerError().body(Map.of("error", "GEMINI_API_KEY not configured"));
        }

        log.info("Translate: promptKey={}, textLength={}", promptKey, text.length());
        String id = rateLimiterService.enqueuePersisted(RateLimiterService.RequestType.TRANSLATE, Map.of("text", text, "promptKey", promptKey));
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("id", id));
    }

    @GetMapping("/{id}")
    public ResponseEntity<Map<String, Object>> pollTranslate(@PathVariable String id) {
        return rateLimiterService.pollResult(id)
                .map(r -> {
                    Map<String, Object> body = new HashMap<>();
                    body.put("status", r.status());
                    if ("DONE".equals(r.status())) {
                        body.putAll(r.result());
                    } else {
                        body.put("error", "Gemini API error: " + r.error());
                    }
                    return ResponseEntity.ok(body);
                })
                .orElse(ResponseEntity.ok(Map.of("status", "PENDING")));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> runTranslate(Map<String, String> payload) {
        String text = payload.get("text");
        String promptKey = payload.get("promptKey");

        var translateConfig = props.getTranslate();
        var promptConfig = translateConfig.getPrompts().get(promptKey);
        String apiKey = translateConfig.getApiKey();

        String fullPrompt = promptConfig.getText() + "\n\n" + text;
        String url = "https://generativelanguage.googleapis.com/v1beta/models/"
                + translateConfig.getModel() + ":generateContent?key=" + apiKey;

        Map<String, Object> requestBody = Map.of(
                "contents", List.of(Map.of("parts", List.of(Map.of("text", fullPrompt))))
        );

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);

        Map<String, Object> response = restTemplate.postForObject(
                url, new HttpEntity<>(requestBody, headers), Map.class);
        String result = extractText(response);
        log.debug("Translate OK: {} chars → {} chars", text.length(), result.length());
        return Map.of("result", result);
    }

    @SuppressWarnings("unchecked")
    private String extractText(Map<String, Object> response) {
        var candidates = (List<Map<String, Object>>) response.get("candidates");
        var content = (Map<String, Object>) candidates.get(0).get("content");
        var parts = (List<Map<String, Object>>) content.get("parts");
        return (String) parts.get(0).get("text");
    }
}

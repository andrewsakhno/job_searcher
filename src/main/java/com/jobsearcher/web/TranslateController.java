package com.jobsearcher.web;

import com.jobsearcher.config.JobSearcherProperties;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/translate")
public class TranslateController {

    private static final Logger log = LoggerFactory.getLogger(TranslateController.class);

    private final JobSearcherProperties props;
    private final RestTemplate restTemplate;

    public TranslateController(JobSearcherProperties props, RestTemplate restTemplate) {
        this.props = props;
        this.restTemplate = restTemplate;
    }

    @GetMapping("/prompts")
    public List<Map<String, String>> getPrompts() {
        return props.getTranslate().getPrompts().entrySet().stream()
                .map(e -> Map.of("key", e.getKey(), "label", e.getValue().getLabel()))
                .toList();
    }

    @PostMapping
    public ResponseEntity<Map<String, String>> translate(@RequestBody Map<String, String> request) {
        String text = request.get("text");
        String promptKey = request.get("promptKey");

        if (text == null || text.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Text is empty"));
        }

        var translateConfig = props.getTranslate();
        var promptConfig = translateConfig.getPrompts().get(promptKey);
        if (promptConfig == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "Unknown prompt key: " + promptKey));
        }

        String apiKey = translateConfig.getApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            return ResponseEntity.internalServerError().body(Map.of("error", "GEMINI_API_KEY not configured"));
        }

        String fullPrompt = promptConfig.getText() + "\n\n" + text;
        String url = "https://generativelanguage.googleapis.com/v1beta/models/"
                + translateConfig.getModel() + ":generateContent?key=" + apiKey;

        Map<String, Object> requestBody = Map.of(
                "contents", List.of(Map.of("parts", List.of(Map.of("text", fullPrompt))))
        );

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);

        log.info("Translate: promptKey={}, textLength={}", promptKey, text.length());
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> response = restTemplate.postForObject(
                    url, new HttpEntity<>(requestBody, headers), Map.class);
            String result = extractText(response);
            log.debug("Translate OK: {} chars → {} chars", text.length(), result.length());
            return ResponseEntity.ok(Map.of("result", result));
        } catch (Exception e) {
            log.warn("Translate FAILED (promptKey={}): {}", promptKey, e.getMessage());
            return ResponseEntity.internalServerError().body(Map.of("error", "Gemini API error: " + e.getMessage()));
        }
    }

    @SuppressWarnings("unchecked")
    private String extractText(Map<String, Object> response) {
        var candidates = (List<Map<String, Object>>) response.get("candidates");
        var content = (Map<String, Object>) candidates.get(0).get("content");
        var parts = (List<Map<String, Object>>) content.get("parts");
        return (String) parts.get(0).get("text");
    }
}

package com.jobsearcher.web;

import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.manager.ModelOverrideManager;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.service.RateLimiterService;
import com.jobsearcher.service.llm.LLMAbstractEngine;
import com.jobsearcher.service.llm.LlmProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/translate")
public class TranslateController {

    private static final Logger log = LoggerFactory.getLogger(TranslateController.class);

    /** Per-request-type model override for translation — {@code "PROVIDER|MODEL"} composite (see {@link RateLimiterService#splitModelOverride}), resolved and fixed into the queue payload at enqueue time. */
    public static final String MODEL_OVERRIDE_KEY = "translate_model_override";

    private final JobSearcherProperties props;
    private final RateLimiterService rateLimiterService;
    private final ModelOverrideManager modelOverrideManager;
    private final JsPropertyManager jsPropertyManager;

    public TranslateController(JobSearcherProperties props, RateLimiterService rateLimiterService,
                               ModelOverrideManager modelOverrideManager, JsPropertyManager jsPropertyManager) {
        this.props = props;
        this.rateLimiterService = rateLimiterService;
        this.modelOverrideManager = modelOverrideManager;
        this.jsPropertyManager = jsPropertyManager;
        rateLimiterService.registerHandler(RateLimiterService.RequestType.TRANSLATE, this::runTranslate);
    }

    /** `js_properties` key holding the user-edited override for one named translate prompt ({@code application.yml}'s {@code job-searcher.translate.prompts.<promptKey>.text}) — unset/blank falls back to that yml text. Unlike every other prompt in the app, translate has several named prompts (per language/style) instead of one, so each gets its own override row rather than a single {@code PROMPT_KEY} constant. */
    public static String promptOverrideKey(String promptKey) {
        return "translate_prompt_override_" + promptKey;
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

        log.info("Translate: promptKey={}, textLength={}", promptKey, text.length());
        String[] override = RateLimiterService.splitModelOverride(
                modelOverrideManager.findValueByKey(MODEL_OVERRIDE_KEY).orElse(""));
        Map<String, String> payload = new HashMap<>();
        payload.put("text", text);
        payload.put("promptKey", promptKey);
        if (!override[0].isEmpty()) {
            payload.put("llmProvider", override[0]);
            payload.put("llmModel", override[1]);
        }
        String id = rateLimiterService.enqueuePersisted(RateLimiterService.RequestType.TRANSLATE, payload);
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

    private Map<String, Object> runTranslate(Map<String, String> payload) throws Exception {
        String text = payload.get("text");
        String promptKey = payload.get("promptKey");

        var promptConfig = props.getTranslate().getPrompts().get(promptKey);
        String promptText = jsPropertyManager.findById(promptOverrideKey(promptKey)).map(JsProperty::getValue)
                .filter(v -> !v.isBlank()).orElse(promptConfig.getText());
        String fullPrompt = promptText + "\n\n" + text;

        // Provider+model override fixed into the payload at enqueue time; use it if present, else the
        // globally-active engine. Routes through the same LLMAbstractEngine cascade as every other
        // request type instead of a direct Gemini REST call.
        LLMAbstractEngine engine = payload.containsKey("llmProvider")
                ? rateLimiterService.getEngine(LlmProvider.valueOf(payload.get("llmProvider")))
                : rateLimiterService.getEngine();
        String model = payload.getOrDefault("llmModel", "");

        String result = engine.submitFrom(fullPrompt, model);
        log.debug("Translate OK: {} chars -> {} chars", text.length(), result.length());
        return Map.of("result", result);
    }
}

package com.jobsearcher.web;

import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.service.CvGenerationService;
import com.jobsearcher.service.CvMatchService;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseBody;

import java.util.Map;

@Controller
public class CvController {

    private static final String CV_KEY_POINTS_KEY = "cv_key_points";

    private final JsPropertyManager jsPropertyManager;

    public CvController(JsPropertyManager jsPropertyManager) {
        this.jsPropertyManager = jsPropertyManager;
    }

    @GetMapping("/cv")
    public String cvPage() {
        return "cv";
    }

    @GetMapping("/api/cv")
    @ResponseBody
    public ResponseEntity<?> getCvKeyPoints() {
        String text = jsPropertyManager.findById(CV_KEY_POINTS_KEY).map(JsProperty::getValue).orElse("");
        return ResponseEntity.ok(Map.of("text", text));
    }

    @PutMapping("/api/cv")
    @ResponseBody
    public ResponseEntity<Void> saveCvKeyPoints(@RequestBody Map<String, String> body) {
        jsPropertyManager.save(new JsProperty(CV_KEY_POINTS_KEY, body.getOrDefault("text", "")));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/api/cv-match-settings")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getCvMatchSettings() {
        String prompt = jsPropertyManager.findById(CvMatchService.PROMPT_KEY)
                .map(JsProperty::getValue).orElse(CvMatchService.DEFAULT_PROMPT);
        int green = intProperty(CvMatchService.THRESHOLD_GREEN_KEY, CvMatchService.DEFAULT_THRESHOLD_GREEN);
        int yellowLow = intProperty(CvMatchService.THRESHOLD_YELLOW_LOW_KEY, CvMatchService.DEFAULT_THRESHOLD_YELLOW_LOW);
        int yellowHigh = intProperty(CvMatchService.THRESHOLD_YELLOW_HIGH_KEY, CvMatchService.DEFAULT_THRESHOLD_YELLOW_HIGH);
        return ResponseEntity.ok(Map.of(
                "prompt", prompt,
                "thresholdGreen", green,
                "thresholdYellowLow", yellowLow,
                "thresholdYellowHigh", yellowHigh
        ));
    }

    @PutMapping("/api/cv-match-settings")
    @ResponseBody
    public ResponseEntity<Void> saveCvMatchSettings(@RequestBody Map<String, Object> body) {
        jsPropertyManager.save(new JsProperty(CvMatchService.PROMPT_KEY,
                String.valueOf(body.getOrDefault("prompt", CvMatchService.DEFAULT_PROMPT))));
        jsPropertyManager.save(new JsProperty(CvMatchService.THRESHOLD_GREEN_KEY,
                String.valueOf(body.getOrDefault("thresholdGreen", CvMatchService.DEFAULT_THRESHOLD_GREEN))));
        jsPropertyManager.save(new JsProperty(CvMatchService.THRESHOLD_YELLOW_LOW_KEY,
                String.valueOf(body.getOrDefault("thresholdYellowLow", CvMatchService.DEFAULT_THRESHOLD_YELLOW_LOW))));
        jsPropertyManager.save(new JsProperty(CvMatchService.THRESHOLD_YELLOW_HIGH_KEY,
                String.valueOf(body.getOrDefault("thresholdYellowHigh", CvMatchService.DEFAULT_THRESHOLD_YELLOW_HIGH))));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/api/cv-generate-settings")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getCvGenerateSettings() {
        // Mirrors CvGenerationService's own fallback: a missing or blank saved value means the default is in effect.
        String prompt = jsPropertyManager.findById(CvGenerationService.PROMPT_KEY)
                .map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(CvGenerationService.DEFAULT_PROMPT);
        return ResponseEntity.ok(Map.of(
                "prompt", prompt,
                "isDefault", prompt.equals(CvGenerationService.DEFAULT_PROMPT)
        ));
    }

    @PutMapping("/api/cv-generate-settings")
    @ResponseBody
    public ResponseEntity<Void> saveCvGenerateSettings(@RequestBody Map<String, String> body) {
        jsPropertyManager.save(new JsProperty(CvGenerationService.PROMPT_KEY, body.getOrDefault("prompt", "")));
        return ResponseEntity.noContent().build();
    }

    private int intProperty(String key, int defaultValue) {
        return jsPropertyManager.findById(key).map(JsProperty::getValue)
                .map(v -> {
                    try {
                        return Integer.parseInt(v.trim());
                    } catch (NumberFormatException e) {
                        return defaultValue;
                    }
                })
                .orElse(defaultValue);
    }
}

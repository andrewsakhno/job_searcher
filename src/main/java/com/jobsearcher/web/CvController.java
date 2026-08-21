package com.jobsearcher.web;

import com.jobsearcher.config.DefaultValuesConfig;
import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.manager.LinkedinReplyRuleManager;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.model.LinkedinReplyRule;
import com.jobsearcher.service.ApplicationEmailMatchService;
import com.jobsearcher.service.CoverLetterGenerationService;
import com.jobsearcher.service.CvGenerationService;
import com.jobsearcher.service.CvMatchService;
import com.jobsearcher.service.FacebookPostRelevanceService;
import com.jobsearcher.service.FacebookPostSummaryService;
import com.jobsearcher.service.KnowledgeBankCombineService;
import com.jobsearcher.service.BrowserAgentService;
import com.jobsearcher.service.LinkedinChatReplyService;
import com.jobsearcher.service.PushNotificationService;
import com.jobsearcher.service.SkillExtractionService;
import com.jobsearcher.service.VacancyDeviationService;
import com.jobsearcher.service.VectorMatchService;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Controller
public class CvController {

    private static final String CV_KEY_POINTS_KEY = "cv_key_points";

    private final JsPropertyManager jsPropertyManager;
    private final DefaultValuesConfig defaultValuesConfig;
    private final JobSearcherProperties props;
    private final LinkedinReplyRuleManager linkedinReplyRuleManager;
    private final VectorMatchService vectorMatchService;

    public CvController(JsPropertyManager jsPropertyManager, DefaultValuesConfig defaultValuesConfig,
                         JobSearcherProperties props, LinkedinReplyRuleManager linkedinReplyRuleManager,
                         VectorMatchService vectorMatchService) {
        this.jsPropertyManager = jsPropertyManager;
        this.defaultValuesConfig = defaultValuesConfig;
        this.props = props;
        this.linkedinReplyRuleManager = linkedinReplyRuleManager;
        this.vectorMatchService = vectorMatchService;
    }

    @GetMapping("/prompts")
    public String promptsPage() {
        return "prompts";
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
        String defaultPrompt = defaultValuesConfig.getCvMatchPrompt();
        String prompt = jsPropertyManager.findById(CvMatchService.PROMPT_KEY)
                .map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(defaultPrompt);
        int green = intProperty(CvMatchService.THRESHOLD_GREEN_KEY, CvMatchService.DEFAULT_THRESHOLD_GREEN);
        int yellowLow = intProperty(CvMatchService.THRESHOLD_YELLOW_LOW_KEY, CvMatchService.DEFAULT_THRESHOLD_YELLOW_LOW);
        int yellowHigh = intProperty(CvMatchService.THRESHOLD_YELLOW_HIGH_KEY, CvMatchService.DEFAULT_THRESHOLD_YELLOW_HIGH);
        return ResponseEntity.ok(Map.of(
                "prompt", prompt,
                "isDefault", prompt.equals(defaultPrompt),
                "thresholdGreen", green,
                "thresholdYellowLow", yellowLow,
                "thresholdYellowHigh", yellowHigh
        ));
    }

    @PutMapping("/api/cv-match-settings")
    @ResponseBody
    public ResponseEntity<Void> saveCvMatchSettings(@RequestBody Map<String, Object> body) {
        jsPropertyManager.save(new JsProperty(CvMatchService.PROMPT_KEY,
                String.valueOf(body.getOrDefault("prompt", ""))));
        jsPropertyManager.save(new JsProperty(CvMatchService.THRESHOLD_GREEN_KEY,
                String.valueOf(body.getOrDefault("thresholdGreen", CvMatchService.DEFAULT_THRESHOLD_GREEN))));
        jsPropertyManager.save(new JsProperty(CvMatchService.THRESHOLD_YELLOW_LOW_KEY,
                String.valueOf(body.getOrDefault("thresholdYellowLow", CvMatchService.DEFAULT_THRESHOLD_YELLOW_LOW))));
        jsPropertyManager.save(new JsProperty(CvMatchService.THRESHOLD_YELLOW_HIGH_KEY,
                String.valueOf(body.getOrDefault("thresholdYellowHigh", CvMatchService.DEFAULT_THRESHOLD_YELLOW_HIGH))));
        return ResponseEntity.noContent().build();
    }

    /** Backs the "Сбросить к дефолту" button on the CV-match prompt — the `default-values.yml` text, never the saved one. */
    @GetMapping("/api/cv-match-settings/default")
    @ResponseBody
    public ResponseEntity<Map<String, String>> getCvMatchSettingsDefault() {
        return ResponseEntity.ok(Map.of("prompt", defaultValuesConfig.getCvMatchPrompt()));
    }

    @GetMapping("/api/cv-match-vector-settings")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getCvMatchVectorSettings() {
        return ResponseEntity.ok(Map.of(
                "threshold", vectorMatchService.getThreshold(),
                "aliases", vectorMatchService.getAliasesRaw()));
    }

    @PutMapping("/api/cv-match-vector-settings")
    @ResponseBody
    public ResponseEntity<Void> saveCvMatchVectorSettings(@RequestBody Map<String, Object> body) {
        double threshold;
        try {
            threshold = Double.parseDouble(String.valueOf(body.get("threshold")));
        } catch (Exception e) {
            threshold = VectorMatchService.DEFAULT_THRESHOLD;
        }
        jsPropertyManager.save(new JsProperty(VectorMatchService.THRESHOLD_KEY, String.valueOf(threshold)));
        jsPropertyManager.save(new JsProperty(VectorMatchService.ALIASES_KEY,
                String.valueOf(body.getOrDefault("aliases", VectorMatchService.DEFAULT_ALIASES))));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/api/cv-match-manual-settings")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getCvMatchManualSettings() {
        String defaultPrompt = defaultValuesConfig.getCvMatchManualPrompt();
        String prompt = jsPropertyManager.findById(CvMatchService.MANUAL_PROMPT_KEY)
                .map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(defaultPrompt);
        return ResponseEntity.ok(Map.of(
                "prompt", prompt,
                "isDefault", prompt.equals(defaultPrompt)
        ));
    }

    @PutMapping("/api/cv-match-manual-settings")
    @ResponseBody
    public ResponseEntity<Void> saveCvMatchManualSettings(@RequestBody Map<String, Object> body) {
        jsPropertyManager.save(new JsProperty(CvMatchService.MANUAL_PROMPT_KEY,
                String.valueOf(body.getOrDefault("prompt", ""))));
        return ResponseEntity.noContent().build();
    }

    /** Backs the "Сбросить к дефолту" button on the manual "Check skills" CV-match prompt — the `default-values.yml` text, never the saved one. */
    @GetMapping("/api/cv-match-manual-settings/default")
    @ResponseBody
    public ResponseEntity<Map<String, String>> getCvMatchManualSettingsDefault() {
        return ResponseEntity.ok(Map.of("prompt", defaultValuesConfig.getCvMatchManualPrompt()));
    }

    @GetMapping("/api/vacancy-deviation-settings")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getVacancyDeviationSettings() {
        String defaultPrompt = defaultValuesConfig.getVacancyDeviationPrompt();
        String prompt = jsPropertyManager.findById(VacancyDeviationService.PROMPT_KEY)
                .map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(defaultPrompt);
        return ResponseEntity.ok(Map.of(
                "prompt", prompt,
                "isDefault", prompt.equals(defaultPrompt)
        ));
    }

    @PutMapping("/api/vacancy-deviation-settings")
    @ResponseBody
    public ResponseEntity<Void> saveVacancyDeviationSettings(@RequestBody Map<String, Object> body) {
        jsPropertyManager.save(new JsProperty(VacancyDeviationService.PROMPT_KEY,
                String.valueOf(body.getOrDefault("prompt", ""))));
        return ResponseEntity.noContent().build();
    }

    /** Backs the "Сбросить к дефолту" button on the vacancy-deviation prompt — the `default-values.yml` text, never the saved one. */
    @GetMapping("/api/vacancy-deviation-settings/default")
    @ResponseBody
    public ResponseEntity<Map<String, String>> getVacancyDeviationSettingsDefault() {
        return ResponseEntity.ok(Map.of("prompt", defaultValuesConfig.getVacancyDeviationPrompt()));
    }

    @GetMapping("/api/fbgroups-summary-settings")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getFbGroupsSummarySettings() {
        String defaultPrompt = defaultValuesConfig.getFacebookPostSummaryPrompt();
        String prompt = jsPropertyManager.findById(FacebookPostSummaryService.PROMPT_KEY)
                .map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(defaultPrompt);
        return ResponseEntity.ok(Map.of(
                "prompt", prompt,
                "isDefault", prompt.equals(defaultPrompt)
        ));
    }

    @PutMapping("/api/fbgroups-summary-settings")
    @ResponseBody
    public ResponseEntity<Void> saveFbGroupsSummarySettings(@RequestBody Map<String, Object> body) {
        jsPropertyManager.save(new JsProperty(FacebookPostSummaryService.PROMPT_KEY,
                String.valueOf(body.getOrDefault("prompt", ""))));
        return ResponseEntity.noContent().build();
    }

    /** Backs the "Сбросить к дефолту" button on the FB Groups summarize prompt — the `default-values.yml` text, never the saved one. */
    @GetMapping("/api/fbgroups-summary-settings/default")
    @ResponseBody
    public ResponseEntity<Map<String, String>> getFbGroupsSummarySettingsDefault() {
        return ResponseEntity.ok(Map.of("prompt", defaultValuesConfig.getFacebookPostSummaryPrompt()));
    }

    @GetMapping("/api/fbgroups-relevance-settings")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getFbGroupsRelevanceSettings() {
        String defaultPrompt = defaultValuesConfig.getFacebookPostRelevancePrompt();
        String prompt = jsPropertyManager.findById(FacebookPostRelevanceService.PROMPT_KEY)
                .map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(defaultPrompt);
        return ResponseEntity.ok(Map.of(
                "prompt", prompt,
                "isDefault", prompt.equals(defaultPrompt)
        ));
    }

    @PutMapping("/api/fbgroups-relevance-settings")
    @ResponseBody
    public ResponseEntity<Void> saveFbGroupsRelevanceSettings(@RequestBody Map<String, Object> body) {
        jsPropertyManager.save(new JsProperty(FacebookPostRelevanceService.PROMPT_KEY,
                String.valueOf(body.getOrDefault("prompt", ""))));
        return ResponseEntity.noContent().build();
    }

    /** Backs the "Сбросить к дефолту" button on the FB Groups relevance prompt — the `default-values.yml` text, never the saved one. */
    @GetMapping("/api/fbgroups-relevance-settings/default")
    @ResponseBody
    public ResponseEntity<Map<String, String>> getFbGroupsRelevanceSettingsDefault() {
        return ResponseEntity.ok(Map.of("prompt", defaultValuesConfig.getFacebookPostRelevancePrompt()));
    }

    @GetMapping("/api/candidate-skill-extraction-settings")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getCandidateSkillExtractionSettings() {
        String defaultPrompt = defaultValuesConfig.getCandidateSkillExtractionPrompt();
        String prompt = jsPropertyManager.findById(SkillExtractionService.PROMPT_KEY)
                .map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(defaultPrompt);
        return ResponseEntity.ok(Map.of(
                "prompt", prompt,
                "isDefault", prompt.equals(defaultPrompt)
        ));
    }

    @PutMapping("/api/candidate-skill-extraction-settings")
    @ResponseBody
    public ResponseEntity<Void> saveCandidateSkillExtractionSettings(@RequestBody Map<String, Object> body) {
        jsPropertyManager.save(new JsProperty(SkillExtractionService.PROMPT_KEY,
                String.valueOf(body.getOrDefault("prompt", ""))));
        return ResponseEntity.noContent().build();
    }

    /** Backs the "Сбросить к дефолту" button on the Skills tab's extraction prompt — the `default-values.yml` text, never the saved one. */
    @GetMapping("/api/candidate-skill-extraction-settings/default")
    @ResponseBody
    public ResponseEntity<Map<String, String>> getCandidateSkillExtractionSettingsDefault() {
        return ResponseEntity.ok(Map.of("prompt", defaultValuesConfig.getCandidateSkillExtractionPrompt()));
    }

    @GetMapping("/api/cv-generate-settings")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getCvGenerateSettings() {
        // Mirrors CvGenerationService's own fallback: a missing or blank saved value means the default is in effect.
        String defaultPrompt = defaultValuesConfig.getCvGeneratePrompt();
        String prompt = jsPropertyManager.findById(CvGenerationService.PROMPT_KEY)
                .map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(defaultPrompt);
        boolean reviewerEnabled = jsPropertyManager.findById(CvGenerationService.REVIEWER_ENABLED_KEY)
                .map(JsProperty::getValue).map(Boolean::parseBoolean).orElse(false);
        boolean optimizedEnabled = jsPropertyManager.findById(CvGenerationService.OPTIMIZED_ENABLED_KEY)
                .map(JsProperty::getValue).map(Boolean::parseBoolean).orElse(false);
        return ResponseEntity.ok(Map.of(
                "prompt", prompt,
                "isDefault", prompt.equals(defaultPrompt),
                "reviewerEnabled", reviewerEnabled,
                "optimizedEnabled", optimizedEnabled
        ));
    }

    @PutMapping("/api/cv-generate-settings")
    @ResponseBody
    public ResponseEntity<Void> saveCvGenerateSettings(@RequestBody Map<String, Object> body) {
        jsPropertyManager.save(new JsProperty(CvGenerationService.PROMPT_KEY,
                String.valueOf(body.getOrDefault("prompt", ""))));
        // Only touch the reviewer/optimized toggles when the caller actually sent them — the
        // /profile page's prompt-only save (same endpoint) omits them and must not silently reset them.
        if (body.containsKey("reviewerEnabled")) {
            jsPropertyManager.save(new JsProperty(CvGenerationService.REVIEWER_ENABLED_KEY,
                    String.valueOf(Boolean.parseBoolean(String.valueOf(body.get("reviewerEnabled"))))));
        }
        if (body.containsKey("optimizedEnabled")) {
            jsPropertyManager.save(new JsProperty(CvGenerationService.OPTIMIZED_ENABLED_KEY,
                    String.valueOf(Boolean.parseBoolean(String.valueOf(body.get("optimizedEnabled"))))));
        }
        return ResponseEntity.noContent().build();
    }

    /** Backs the "Сбросить к дефолту" button on the CV-generation prompt — the `default-values.yml` text, not `CvGenerationService`'s old blank-means-default fallback. */
    @GetMapping("/api/cv-generate-settings/default")
    @ResponseBody
    public ResponseEntity<Map<String, String>> getCvGenerateSettingsDefault() {
        return ResponseEntity.ok(Map.of("prompt", defaultValuesConfig.getCvGeneratePrompt()));
    }

    @GetMapping("/api/cover-letter-settings")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getCoverLetterSettings() {
        // Mirrors CoverLetterGenerationService's own fallback: a missing or blank saved value means the default is in effect.
        String defaultPrompt = defaultValuesConfig.getCoverLetterGeneratePrompt();
        String prompt = jsPropertyManager.findById(CoverLetterGenerationService.PROMPT_KEY)
                .map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(defaultPrompt);
        return ResponseEntity.ok(Map.of(
                "prompt", prompt,
                "isDefault", prompt.equals(defaultPrompt)
        ));
    }

    @PutMapping("/api/cover-letter-settings")
    @ResponseBody
    public ResponseEntity<Void> saveCoverLetterSettings(@RequestBody Map<String, Object> body) {
        jsPropertyManager.save(new JsProperty(CoverLetterGenerationService.PROMPT_KEY,
                String.valueOf(body.getOrDefault("prompt", ""))));
        return ResponseEntity.noContent().build();
    }

    /** Backs the "Сбросить к дефолту" button on the cover-letter-generation prompt — the `default-values.yml` text. */
    @GetMapping("/api/cover-letter-settings/default")
    @ResponseBody
    public ResponseEntity<Map<String, String>> getCoverLetterSettingsDefault() {
        return ResponseEntity.ok(Map.of("prompt", defaultValuesConfig.getCoverLetterGeneratePrompt()));
    }

    @GetMapping("/api/cv-generate-reviewer-settings")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getCvGenerateReviewerSettings() {
        // Mirrors CvGenerationService's own fallback: a missing or blank saved value means the default is in effect.
        String defaultPrompt = defaultValuesConfig.getCvGenerateReviewerPrompt();
        String prompt = jsPropertyManager.findById(CvGenerationService.REVIEWER_PROMPT_KEY)
                .map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(defaultPrompt);
        return ResponseEntity.ok(Map.of(
                "prompt", prompt,
                "isDefault", prompt.equals(defaultPrompt)
        ));
    }

    @PutMapping("/api/cv-generate-reviewer-settings")
    @ResponseBody
    public ResponseEntity<Void> saveCvGenerateReviewerSettings(@RequestBody Map<String, Object> body) {
        jsPropertyManager.save(new JsProperty(CvGenerationService.REVIEWER_PROMPT_KEY,
                String.valueOf(body.getOrDefault("prompt", ""))));
        return ResponseEntity.noContent().build();
    }

    /** Backs the "Сбросить к дефолту" button on the CV reviewer-pass prompt — the `default-values.yml` text. */
    @GetMapping("/api/cv-generate-reviewer-settings/default")
    @ResponseBody
    public ResponseEntity<Map<String, String>> getCvGenerateReviewerSettingsDefault() {
        return ResponseEntity.ok(Map.of("prompt", defaultValuesConfig.getCvGenerateReviewerPrompt()));
    }

    @GetMapping("/api/cv-generate-clarification-settings")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getCvGenerateClarificationSettings() {
        // Mirrors CvGenerationService's own fallback: a missing or blank saved value means the default is in effect.
        String defaultPrompt = defaultValuesConfig.getCvGenerateClarificationPrompt();
        String prompt = jsPropertyManager.findById(CvGenerationService.CLARIFICATION_PROMPT_KEY)
                .map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(defaultPrompt);
        return ResponseEntity.ok(Map.of(
                "prompt", prompt,
                "isDefault", prompt.equals(defaultPrompt)
        ));
    }

    @PutMapping("/api/cv-generate-clarification-settings")
    @ResponseBody
    public ResponseEntity<Void> saveCvGenerateClarificationSettings(@RequestBody Map<String, Object> body) {
        jsPropertyManager.save(new JsProperty(CvGenerationService.CLARIFICATION_PROMPT_KEY,
                String.valueOf(body.getOrDefault("prompt", ""))));
        return ResponseEntity.noContent().build();
    }

    /** Backs the "Сбросить к дефолту" button on the CV clarification prompt — the `default-values.yml` text. */
    @GetMapping("/api/cv-generate-clarification-settings/default")
    @ResponseBody
    public ResponseEntity<Map<String, String>> getCvGenerateClarificationSettingsDefault() {
        return ResponseEntity.ok(Map.of("prompt", defaultValuesConfig.getCvGenerateClarificationPrompt()));
    }

    @GetMapping("/api/cv-generate-base-settings")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getCvGenerateBaseSettings() {
        String defaultPrompt = defaultValuesConfig.getCvGenerateBasePrompt();
        String prompt = jsPropertyManager.findById(CvGenerationService.BASE_PROMPT_KEY)
                .map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(defaultPrompt);
        return ResponseEntity.ok(Map.of(
                "prompt", prompt,
                "isDefault", prompt.equals(defaultPrompt)
        ));
    }

    @PutMapping("/api/cv-generate-base-settings")
    @ResponseBody
    public ResponseEntity<Void> saveCvGenerateBaseSettings(@RequestBody Map<String, Object> body) {
        jsPropertyManager.save(new JsProperty(CvGenerationService.BASE_PROMPT_KEY,
                String.valueOf(body.getOrDefault("prompt", ""))));
        return ResponseEntity.noContent().build();
    }

    /** Backs the "Сбросить к дефолту" button on the optimized path's base-document prompt — the `default-values.yml` text. */
    @GetMapping("/api/cv-generate-base-settings/default")
    @ResponseBody
    public ResponseEntity<Map<String, String>> getCvGenerateBaseSettingsDefault() {
        return ResponseEntity.ok(Map.of("prompt", defaultValuesConfig.getCvGenerateBasePrompt()));
    }

    @GetMapping("/api/cv-generate-patch-settings")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getCvGeneratePatchSettings() {
        String defaultPrompt = defaultValuesConfig.getCvGeneratePatchPrompt();
        String prompt = jsPropertyManager.findById(CvGenerationService.PATCH_PROMPT_KEY)
                .map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(defaultPrompt);
        return ResponseEntity.ok(Map.of(
                "prompt", prompt,
                "isDefault", prompt.equals(defaultPrompt)
        ));
    }

    @PutMapping("/api/cv-generate-patch-settings")
    @ResponseBody
    public ResponseEntity<Void> saveCvGeneratePatchSettings(@RequestBody Map<String, Object> body) {
        jsPropertyManager.save(new JsProperty(CvGenerationService.PATCH_PROMPT_KEY,
                String.valueOf(body.getOrDefault("prompt", ""))));
        return ResponseEntity.noContent().build();
    }

    /** Backs the "Сбросить к дефолту" button on the optimized path's per-vacancy patch prompt — the `default-values.yml` text. */
    @GetMapping("/api/cv-generate-patch-settings/default")
    @ResponseBody
    public ResponseEntity<Map<String, String>> getCvGeneratePatchSettingsDefault() {
        return ResponseEntity.ok(Map.of("prompt", defaultValuesConfig.getCvGeneratePatchPrompt()));
    }

    @GetMapping("/api/email-classify-settings")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getEmailClassifySettings() {
        // Mirrors ApplicationEmailMatchService's own fallback: a missing or blank saved value means the default is in effect.
        String defaultPrompt = defaultValuesConfig.getEmailClassifyPrompt();
        String prompt = jsPropertyManager.findById(ApplicationEmailMatchService.PROMPT_KEY)
                .map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(defaultPrompt);
        return ResponseEntity.ok(Map.of(
                "prompt", prompt,
                "isDefault", prompt.equals(defaultPrompt)
        ));
    }

    @PutMapping("/api/email-classify-settings")
    @ResponseBody
    public ResponseEntity<Void> saveEmailClassifySettings(@RequestBody Map<String, Object> body) {
        jsPropertyManager.save(new JsProperty(ApplicationEmailMatchService.PROMPT_KEY,
                String.valueOf(body.getOrDefault("prompt", ""))));
        return ResponseEntity.noContent().build();
    }

    /** Backs the "Сбросить к дефолту" button on the email-classification prompt — the `default-values.yml` text. */
    @GetMapping("/api/email-classify-settings/default")
    @ResponseBody
    public ResponseEntity<Map<String, String>> getEmailClassifySettingsDefault() {
        return ResponseEntity.ok(Map.of("prompt", defaultValuesConfig.getEmailClassifyPrompt()));
    }

    @GetMapping("/api/kb-combine-settings")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getKbCombineSettings() {
        // Mirrors KnowledgeBankCombineService's own fallback: a missing or blank saved value means the default is in effect.
        String defaultPrompt = defaultValuesConfig.getKbCombinePrompt();
        String prompt = jsPropertyManager.findById(KnowledgeBankCombineService.PROMPT_KEY)
                .map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(defaultPrompt);
        return ResponseEntity.ok(Map.of(
                "prompt", prompt,
                "isDefault", prompt.equals(defaultPrompt)
        ));
    }

    @PutMapping("/api/kb-combine-settings")
    @ResponseBody
    public ResponseEntity<Void> saveKbCombineSettings(@RequestBody Map<String, Object> body) {
        jsPropertyManager.save(new JsProperty(KnowledgeBankCombineService.PROMPT_KEY,
                String.valueOf(body.getOrDefault("prompt", ""))));
        return ResponseEntity.noContent().build();
    }

    /** Backs the "Сбросить к дефолту" button on the KB-combine prompt — the `default-values.yml` text. */
    @GetMapping("/api/kb-combine-settings/default")
    @ResponseBody
    public ResponseEntity<Map<String, String>> getKbCombineSettingsDefault() {
        return ResponseEntity.ok(Map.of("prompt", defaultValuesConfig.getKbCombinePrompt()));
    }

    @GetMapping("/api/linkedin-chat-settings")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getLinkedinChatSettings() {
        // Mirrors LinkedinChatReplyService's own fallback: a missing or blank saved value means the default is in effect.
        String defaultPrompt = defaultValuesConfig.getLinkedinChatReplyPrompt();
        String prompt = jsPropertyManager.findById(LinkedinChatReplyService.PROMPT_KEY)
                .map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(defaultPrompt);
        int autoSendTimeoutSeconds = jsPropertyManager.findById(LinkedinChatReplyService.AUTO_SEND_TIMEOUT_KEY)
                .map(JsProperty::getValue)
                .flatMap(this::parsePositiveInt)
                .orElse(LinkedinChatReplyService.DEFAULT_AUTO_SEND_TIMEOUT_SECONDS);
        boolean autoAnswerEnabled = jsPropertyManager.findById(LinkedinChatReplyService.AUTO_ANSWER_ENABLED_KEY)
                .map(JsProperty::getValue).map(Boolean::parseBoolean).orElse(false);
        int managedStaleHours = jsPropertyManager.findById(LinkedinChatReplyService.MANAGED_STALE_HOURS_KEY)
                .map(JsProperty::getValue)
                .flatMap(this::parsePositiveInt)
                .orElse(LinkedinChatReplyService.DEFAULT_MANAGED_STALE_HOURS);
        boolean pushConfigured = jsPropertyManager.findById(PushNotificationService.SERVICE_ACCOUNT_KEY)
                .map(JsProperty::getValue).filter(v -> !v.isBlank()).isPresent();
        boolean deviceTokenRegistered = jsPropertyManager.findById(PushNotificationService.DEVICE_TOKEN_KEY)
                .map(JsProperty::getValue).filter(v -> !v.isBlank()).isPresent();
        return ResponseEntity.ok(Map.of(
                "prompt", prompt,
                "isDefault", prompt.equals(defaultPrompt),
                "autoSendTimeoutSeconds", autoSendTimeoutSeconds,
                "autoAnswerEnabled", autoAnswerEnabled,
                "managedStaleHours", managedStaleHours,
                "pushConfigured", pushConfigured,
                "deviceTokenRegistered", deviceTokenRegistered
        ));
    }

    @PutMapping("/api/linkedin-chat-settings")
    @ResponseBody
    public ResponseEntity<Void> saveLinkedinChatSettings(@RequestBody Map<String, Object> body) {
        jsPropertyManager.save(new JsProperty(LinkedinChatReplyService.PROMPT_KEY,
                String.valueOf(body.getOrDefault("prompt", ""))));
        Optional<Integer> timeout = parsePositiveInt(String.valueOf(body.get("autoSendTimeoutSeconds")));
        jsPropertyManager.save(new JsProperty(LinkedinChatReplyService.AUTO_SEND_TIMEOUT_KEY,
                String.valueOf(timeout.orElse(LinkedinChatReplyService.DEFAULT_AUTO_SEND_TIMEOUT_SECONDS))));
        jsPropertyManager.save(new JsProperty(LinkedinChatReplyService.AUTO_ANSWER_ENABLED_KEY,
                String.valueOf(Boolean.parseBoolean(String.valueOf(body.get("autoAnswerEnabled"))))));
        Optional<Integer> staleHours = parsePositiveInt(String.valueOf(body.get("managedStaleHours")));
        jsPropertyManager.save(new JsProperty(LinkedinChatReplyService.MANAGED_STALE_HOURS_KEY,
                String.valueOf(staleHours.orElse(LinkedinChatReplyService.DEFAULT_MANAGED_STALE_HOURS))));
        // Blank/absent means "leave whatever's already saved untouched" — the GET side never echoes
        // the secret back for display, so there's nothing for the UI to resubmit unchanged.
        Object serviceAccountJson = body.get("firebaseServiceAccountJson");
        if (serviceAccountJson != null && !String.valueOf(serviceAccountJson).isBlank()) {
            jsPropertyManager.save(new JsProperty(PushNotificationService.SERVICE_ACCOUNT_KEY, String.valueOf(serviceAccountJson)));
        }
        return ResponseEntity.noContent().build();
    }

    private Optional<Integer> parsePositiveInt(String raw) {
        try {
            int value = Integer.parseInt(raw.trim());
            return value > 0 ? Optional.of(value) : Optional.empty();
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /** Backs the "Сбросить к дефолту" button on the LinkedIn chat reply prompt — the `default-values.yml` text. */
    @GetMapping("/api/linkedin-chat-settings/default")
    @ResponseBody
    public ResponseEntity<Map<String, String>> getLinkedinChatSettingsDefault() {
        return ResponseEntity.ok(Map.of("prompt", defaultValuesConfig.getLinkedinChatReplyPrompt()));
    }

    /** Candidate-curated "situation → guidance" rules folded into every LinkedIn chat reply prompt — see {@link LinkedinChatReplyService#appendReplyRules}. */
    @GetMapping("/api/linkedin-reply-rules")
    @ResponseBody
    public ResponseEntity<List<Map<String, Object>>> getLinkedinReplyRules() {
        List<Map<String, Object>> rules = linkedinReplyRuleManager.findAll().stream()
                .map(CvController::linkedinReplyRuleJson)
                .toList();
        return ResponseEntity.ok(rules);
    }

    @PostMapping("/api/linkedin-reply-rules")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> createLinkedinReplyRule(@RequestBody Map<String, String> body) {
        String situation = String.valueOf(body.getOrDefault("situation", "")).trim();
        String guidance = String.valueOf(body.getOrDefault("guidance", "")).trim();
        String tone = String.valueOf(body.getOrDefault("tone", "")).trim();
        if (situation.isEmpty() || guidance.isEmpty()) {
            return ResponseEntity.badRequest().build();
        }
        LinkedinReplyRule rule = linkedinReplyRuleManager.create(situation, guidance, tone);
        return ResponseEntity.ok(linkedinReplyRuleJson(rule));
    }

    @PutMapping("/api/linkedin-reply-rules/{id}")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> updateLinkedinReplyRule(@PathVariable Long id, @RequestBody Map<String, String> body) {
        String situation = String.valueOf(body.getOrDefault("situation", "")).trim();
        String guidance = String.valueOf(body.getOrDefault("guidance", "")).trim();
        String tone = String.valueOf(body.getOrDefault("tone", "")).trim();
        if (situation.isEmpty() || guidance.isEmpty()) {
            return ResponseEntity.badRequest().build();
        }
        LinkedinReplyRule rule = linkedinReplyRuleManager.update(id, situation, guidance, tone);
        return ResponseEntity.ok(linkedinReplyRuleJson(rule));
    }

    private static Map<String, Object> linkedinReplyRuleJson(LinkedinReplyRule r) {
        Map<String, Object> json = new HashMap<>();
        json.put("id", r.getId());
        json.put("situation", r.getSituation());
        json.put("guidance", r.getGuidance());
        json.put("tone", r.getTone() == null ? "" : r.getTone());
        return json;
    }

    @DeleteMapping("/api/linkedin-reply-rules/{id}")
    @ResponseBody
    public ResponseEntity<Void> deleteLinkedinReplyRule(@PathVariable Long id) {
        linkedinReplyRuleManager.delete(id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/api/browser-agent-settings")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getBrowserAgentSettings() {
        // Mirrors LinkedIn chat settings' own fallback: a missing or blank saved value means the default is in effect.
        String defaultPrompt = defaultValuesConfig.getBrowserAgentPrompt();
        String prompt = jsPropertyManager.findById(BrowserAgentService.PROMPT_KEY)
                .map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(defaultPrompt);
        return ResponseEntity.ok(Map.of(
                "prompt", prompt,
                "isDefault", prompt.equals(defaultPrompt)
        ));
    }

    @PutMapping("/api/browser-agent-settings")
    @ResponseBody
    public ResponseEntity<Void> saveBrowserAgentSettings(@RequestBody Map<String, Object> body) {
        jsPropertyManager.save(new JsProperty(BrowserAgentService.PROMPT_KEY,
                String.valueOf(body.getOrDefault("prompt", ""))));
        return ResponseEntity.noContent().build();
    }

    /** Backs the "Сбросить к дефолту" button on the Browser Agent prompt — the `default-values.yml` text. */
    @GetMapping("/api/browser-agent-settings/default")
    @ResponseBody
    public ResponseEntity<Map<String, String>> getBrowserAgentSettingsDefault() {
        return ResponseEntity.ok(Map.of("prompt", defaultValuesConfig.getBrowserAgentPrompt()));
    }

    /**
     * Translate has several named prompts (per language/style, {@code application.yml}'s
     * {@code job-searcher.translate.prompts}) instead of one — returns all of them with their current
     * (possibly overridden, see {@link com.jobsearcher.web.TranslateController#promptOverrideKey}) text,
     * for the {@code /prompts} "Translate" tab to render one textarea+save per prompt.
     */
    @GetMapping("/api/translate-settings")
    @ResponseBody
    public ResponseEntity<List<Map<String, Object>>> getTranslateSettings() {
        List<Map<String, Object>> result = new ArrayList<>();
        props.getTranslate().getPrompts().forEach((key, cfg) -> {
            String defaultText = cfg.getText();
            String text = jsPropertyManager.findById(TranslateController.promptOverrideKey(key))
                    .map(JsProperty::getValue)
                    .filter(v -> !v.isBlank())
                    .orElse(defaultText);
            result.add(Map.of(
                    "key", key,
                    "label", cfg.getLabel(),
                    "text", text,
                    "isDefault", text.equals(defaultText)
            ));
        });
        return ResponseEntity.ok(result);
    }

    @PutMapping("/api/translate-settings")
    @ResponseBody
    public ResponseEntity<Void> saveTranslateSettings(@RequestBody Map<String, String> body) {
        String key = body.get("key");
        if (key == null || props.getTranslate().getPrompts().get(key) == null) {
            return ResponseEntity.badRequest().build();
        }
        jsPropertyManager.save(new JsProperty(TranslateController.promptOverrideKey(key),
                body.getOrDefault("text", "")));
        return ResponseEntity.noContent().build();
    }

    /** Backs the "Сбросить к дефолту" button on one translate prompt — the `application.yml` text for that {@code key}. */
    @GetMapping("/api/translate-settings/default")
    @ResponseBody
    public ResponseEntity<Map<String, String>> getTranslateSettingsDefault(@RequestParam String key) {
        var cfg = props.getTranslate().getPrompts().get(key);
        if (cfg == null) return ResponseEntity.badRequest().build();
        return ResponseEntity.ok(Map.of("text", cfg.getText()));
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

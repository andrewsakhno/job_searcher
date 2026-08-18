package com.jobsearcher.web;

import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.manager.ModelOverrideManager;
import com.jobsearcher.manager.ModelTakerManager;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.service.ApplicationEmailMatchService;
import com.jobsearcher.service.BrowserAgentService;
import com.jobsearcher.service.CoverLetterGenerationService;
import com.jobsearcher.service.CvGenerationService;
import com.jobsearcher.service.CvMatchService;
import com.jobsearcher.service.FacebookPostRelevanceService;
import com.jobsearcher.service.FacebookPostSummaryService;
import com.jobsearcher.service.KnowledgeBankCombineService;
import com.jobsearcher.service.KnowledgeBankDialogueService;
import com.jobsearcher.service.LinkedinChatReplyService;
import com.jobsearcher.service.LinkedinContactSummaryService;
import com.jobsearcher.service.LinkedinCvIntentClassifierService;
import com.jobsearcher.service.RateLimiterService;
import com.jobsearcher.service.SkillExtractionService;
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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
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
    private final ModelOverrideManager modelOverrideManager;
    private final ModelTakerManager modelTakerManager;
    private final RestTemplate restTemplate;
    private final RateLimiterService rateLimiterService;

    public LlmConfigController(JsPropertyManager jsPropertyManager, ModelOverrideManager modelOverrideManager,
                                ModelTakerManager modelTakerManager, RestTemplate restTemplate,
                                RateLimiterService rateLimiterService) {
        this.jsPropertyManager = jsPropertyManager;
        this.modelOverrideManager = modelOverrideManager;
        this.modelTakerManager = modelTakerManager;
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
        response.put("backoffReason", activeEngine.getBackoffReason());
        response.put("quotaExhausted", activeEngine.isQuotaExhausted());
        response.put("quotaExhaustedUntilMillis", activeEngine.getQuotaExhaustedUntilMillis());
        response.put("llmQueue", llmQueue);
        response.put("llmQueueTotal", llmQueue.size());
        response.put("llmQueuePaused", rateLimiterService.isPaused());
        // Checked across BOTH providers (not just the active one) so the navbar warning shows up even
        // while the flagged model belongs to whichever provider isn't currently selected.
        boolean hasUnavailableModels = Arrays.stream(LlmProvider.values())
                .anyMatch(p -> !rateLimiterService.getEngine(p).unavailableModels().isEmpty());
        response.put("hasUnavailableModels", hasUnavailableModels);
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
            response.put("availableModels", modelsFromCsv(LLMGeminiEngine.VERIFIED_MODELS_KEY));
            response.put("allModelsExhaustedWaitHours", gemini.getAllModelsExhaustedWaitHours());
            response.put("unavailableModels", gemini.unavailablePaidModels());
            response.put("rateLimitIntervalSecs", engine.getIntervalSecs());
            response.put("maxAttempts", longProperty(RateLimiterService.QUOTA_MAX_ATTEMPTS_KEY, RateLimiterService.DEFAULT_QUOTA_MAX_ATTEMPTS));
            response.put("effectiveIntervalSecs", gemini.getEffectiveIntervalSecs(gemini.paidCascadeModels()));
            response.put("backoffReason", gemini.getBackoffReason(gemini.paidCascadeModels()));
            response.put("embeddingModel", gemini.getEmbeddingModelId());
        } else {
            LLMOllamaEngine ollama = (LLMOllamaEngine) engine;
            response.put("baseUrl", ollama.currentBaseUrl());
            response.put("models", modelsFromCsv(LLMOllamaEngine.MODELS_KEY));
            response.put("availableModels", modelsFromCsv(LLMOllamaEngine.VERIFIED_MODELS_KEY));
            response.put("timeoutSecs", ollama.getTimeoutSecs());
            response.put("embeddingModel", ollama.getEmbeddingModelId());
            response.put("rateLimitIntervalSecs", engine.getIntervalSecs());
            response.put("maxAttempts", longProperty(LLMOllamaEngine.MAX_ATTEMPTS_KEY, LLMOllamaEngine.DEFAULT_MAX_ATTEMPTS));
            response.put("effectiveIntervalSecs", engine.getEffectiveIntervalSecs());
            response.put("backoffReason", engine.getBackoffReason());
        }
        response.put("isActive", rateLimiterService.getActiveProvider() == provider);
        return ResponseEntity.ok(response);
    }

    /** Free-tier mirror of {@link #getConfig} — same shape, scoped to {@link LLMGeminiEngine}'s free key/models/rate-limit. No {@code isActive}/active-provider toggle: the free tier isn't a peer-selectable provider, it's tried first automatically within the GEMINI cascade (see {@link LLMGeminiEngine} Javadoc). */
    @GetMapping("/api/llm-config/gemini-free")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getGeminiFreeConfig() {
        LLMGeminiEngine gemini = (LLMGeminiEngine) rateLimiterService.getEngine(LlmProvider.GEMINI);
        String apiKey = gemini.currentFreeApiKey();
        boolean hasApiKey = !apiKey.isBlank();
        Map<String, Object> response = new HashMap<>();
        response.put("hasApiKey", hasApiKey);
        response.put("apiKeyMasked", hasApiKey
                ? "•".repeat(Math.max(0, apiKey.length() - 4)) + apiKey.substring(Math.max(0, apiKey.length() - 4))
                : "");
        response.put("models", modelsFromCsv(LLMGeminiEngine.FREE_MODELS_KEY));
        response.put("availableModels", modelsFromCsv(LLMGeminiEngine.FREE_VERIFIED_MODELS_KEY));
        response.put("unavailableModels", gemini.unavailableFreeModels());
        response.put("rateLimitIntervalSecs", longProperty(LLMGeminiEngine.FREE_RATE_LIMIT_INTERVAL_SECS_KEY, LLMGeminiEngine.FREE_DEFAULT_INTERVAL_SECS));
        response.put("maxAttempts", longProperty(LLMGeminiEngine.FREE_QUOTA_MAX_ATTEMPTS_KEY, LLMGeminiEngine.FREE_DEFAULT_QUOTA_MAX_ATTEMPTS));
        response.put("effectiveIntervalSecs", gemini.getEffectiveIntervalSecs(gemini.configuredFreeModels()));
        response.put("backoffReason", gemini.getBackoffReason(gemini.configuredFreeModels()));
        return ResponseEntity.ok(response);
    }

    /** Free-tier mirror of {@link #saveConfig} for GEMINI. */
    @PutMapping("/api/llm-config/gemini-free")
    @ResponseBody
    public ResponseEntity<Void> saveGeminiFreeConfig(@RequestBody Map<String, Object> body) {
        List<String> models = body.get("models") instanceof List<?> list
                ? list.stream().map(String::valueOf).map(String::trim).filter(m -> !m.isEmpty()).toList()
                : List.of();
        if (models.isEmpty()) return ResponseEntity.badRequest().build();

        LLMGeminiEngine gemini = (LLMGeminiEngine) rateLimiterService.getEngine(LlmProvider.GEMINI);
        String apiKey = String.valueOf(body.getOrDefault("apiKey", "")).trim();
        // Blank apiKey means the user only changed the model selection — keep the stored free key, same as the paid tab.
        if (apiKey.isBlank()) apiKey = gemini.currentFreeApiKey();
        if (apiKey.isBlank()) return ResponseEntity.badRequest().build();
        jsPropertyManager.save(new JsProperty(LLMGeminiEngine.FREE_API_KEY_KEY, apiKey));
        jsPropertyManager.save(new JsProperty(LLMGeminiEngine.FREE_MODELS_KEY, String.join(",", models)));
        List<String> stillUnavailable = gemini.unavailableFreeModels().stream().filter(models::contains).toList();
        jsPropertyManager.save(new JsProperty(LLMGeminiEngine.FREE_UNAVAILABLE_MODELS_KEY, String.join(",", stillUnavailable)));
        return ResponseEntity.noContent().build();
    }

    /** Free-tier mirror of {@code POST /api/llm-config/GEMINI/verify} — rides the same {@code VERIFY_KEY} queue lane/handler ({@link #runVerifyGemini}), tagged {@code tier=free} so the handler persists into the free-tier keys instead of the paid ones. Polled via the existing {@code GET /api/llm-config/GEMINI/verify/{id}} (provider/tier-agnostic — it just echoes {@link RateLimiterService#pollResult}). */
    @PostMapping("/api/llm-config/gemini-free/verify")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> verifyGeminiFree(@RequestBody Map<String, String> body) {
        String apiKey = body.getOrDefault("apiKey", "");
        if (apiKey.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "API key is empty"));
        }
        String id = rateLimiterService.enqueuePersisted(RateLimiterService.RequestType.VERIFY_KEY,
                Map.of("apiKey", apiKey, "tier", "free", "source", "webapp:LlmConfigController#verifyGeminiFree (/llm-config free-tier key verify)"));
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("id", id));
    }

    /** Free-tier mirror of {@link #saveRateLimit} for GEMINI. */
    @PutMapping("/api/llm-config/gemini-free/rate-limit")
    @ResponseBody
    public ResponseEntity<?> saveGeminiFreeRateLimit(@RequestBody Map<String, Object> body) {
        long intervalSecs;
        long maxAttempts;
        try {
            intervalSecs = positiveLong(body.get("intervalSecs"));
            maxAttempts = positiveLong(body.get("maxAttempts"));
        } catch (NumberFormatException | NullPointerException e) {
            return ResponseEntity.badRequest().body(Map.of("error", "intervalSecs/maxAttempts must be positive numbers"));
        }
        jsPropertyManager.save(new JsProperty(LLMGeminiEngine.FREE_RATE_LIMIT_INTERVAL_SECS_KEY, String.valueOf(intervalSecs)));
        jsPropertyManager.save(new JsProperty(LLMGeminiEngine.FREE_QUOTA_MAX_ATTEMPTS_KEY, String.valueOf(maxAttempts)));
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/api/llm-config/{provider}")
    @ResponseBody
    public ResponseEntity<Void> saveConfig(@PathVariable LlmProvider provider, @RequestBody Map<String, Object> body) {
        List<String> models = body.get("models") instanceof List<?> list
                ? list.stream().map(String::valueOf).map(String::trim).filter(m -> !m.isEmpty()).toList()
                : List.of();
        if (models.isEmpty()) return ResponseEntity.badRequest().build();

        String embeddingModel = String.valueOf(body.getOrDefault("embeddingModel", "")).trim();

        if (provider == LlmProvider.GEMINI) {
            String apiKey = String.valueOf(body.getOrDefault("apiKey", "")).trim();
            // Blank apiKey means the user only changed the model selection (the field is never
            // re-filled with the real key after load, only shown masked) — keep the stored key.
            if (apiKey.isBlank()) apiKey = ((LLMGeminiEngine) rateLimiterService.getEngine(provider)).currentApiKey();
            if (apiKey.isBlank()) return ResponseEntity.badRequest().build();
            jsPropertyManager.save(new JsProperty(LLMGeminiEngine.API_KEY_KEY, apiKey));
            jsPropertyManager.save(new JsProperty(LLMGeminiEngine.MODELS_KEY, String.join(",", models)));
            // A model dropped from the selection is no longer "flagged red" for the navbar/queue-badge
            // warning — unavailableModels() otherwise stays stale forever since it's only cleared by a
            // successful call (see LLMGeminiEngine#onModelSucceeded), which a deselected model never gets.
            List<String> stillUnavailable = ((LLMGeminiEngine) rateLimiterService.getEngine(provider)).unavailablePaidModels()
                    .stream().filter(models::contains).toList();
            jsPropertyManager.save(new JsProperty(LLMGeminiEngine.UNAVAILABLE_MODELS_KEY, String.join(",", stillUnavailable)));
            if (!embeddingModel.isBlank()) jsPropertyManager.save(new JsProperty(LLMGeminiEngine.EMBEDDING_MODEL_KEY, embeddingModel));
        } else {
            String baseUrl = String.valueOf(body.getOrDefault("baseUrl", "")).trim();
            if (baseUrl.isBlank()) baseUrl = ((LLMOllamaEngine) rateLimiterService.getEngine(provider)).currentBaseUrl();
            if (baseUrl.isBlank()) return ResponseEntity.badRequest().build();
            jsPropertyManager.save(new JsProperty(LLMOllamaEngine.BASE_URL_KEY, baseUrl));
            jsPropertyManager.save(new JsProperty(LLMOllamaEngine.MODELS_KEY, String.join(",", models)));
            if (!embeddingModel.isBlank()) jsPropertyManager.save(new JsProperty(LLMOllamaEngine.EMBEDDING_MODEL_KEY, embeddingModel));
        }
        return ResponseEntity.noContent().build();
    }

    /** `js_properties` key holding each generating/classifying request type's provider+model override (see {@link RateLimiterService#splitModelOverride}). VERIFY_KEY has no override. */
    private static final Map<RateLimiterService.RequestType, String> MODEL_OVERRIDE_KEYS = Map.ofEntries(
            Map.entry(RateLimiterService.RequestType.CV_MATCH, CvMatchService.VACANCY_SCORE_MODEL_KEY),
            Map.entry(RateLimiterService.RequestType.CV_MATCH_MANUAL, CvMatchService.MANUAL_MODEL_KEY),
            Map.entry(RateLimiterService.RequestType.CV_GENERATE, CvGenerationService.MODEL_OVERRIDE_KEY),
            Map.entry(RateLimiterService.RequestType.COVER_LETTER_GENERATE, CoverLetterGenerationService.MODEL_OVERRIDE_KEY),
            Map.entry(RateLimiterService.RequestType.EMAIL_CLASSIFY, ApplicationEmailMatchService.MODEL_OVERRIDE_KEY),
            Map.entry(RateLimiterService.RequestType.TRANSLATE, TranslateController.MODEL_OVERRIDE_KEY),
            Map.entry(RateLimiterService.RequestType.KB_DIALOGUE, KnowledgeBankDialogueService.MODEL_OVERRIDE_KEY),
            Map.entry(RateLimiterService.RequestType.KB_COMBINE, KnowledgeBankCombineService.MODEL_OVERRIDE_KEY),
            Map.entry(RateLimiterService.RequestType.LINKEDIN_CHAT_REPLY, LinkedinChatReplyService.MODEL_OVERRIDE_KEY),
            Map.entry(RateLimiterService.RequestType.LINKEDIN_CHAT_REPLY_REPHRASE, LinkedinChatReplyService.REPHRASE_MODEL_OVERRIDE_KEY),
            Map.entry(RateLimiterService.RequestType.LINKEDIN_CV_INTENT_CLASSIFY, LinkedinCvIntentClassifierService.MODEL_OVERRIDE_KEY),
            Map.entry(RateLimiterService.RequestType.SUMMARIZE_FB_POST, FacebookPostSummaryService.MODEL_OVERRIDE_KEY),
            Map.entry(RateLimiterService.RequestType.RELEVANCE_FB_POST, FacebookPostRelevanceService.MODEL_OVERRIDE_KEY),
            Map.entry(RateLimiterService.RequestType.BROWSER_AGENT_STEP, BrowserAgentService.MODEL_OVERRIDE_KEY),
            Map.entry(RateLimiterService.RequestType.LINKEDIN_CONTACT_SUMMARY, LinkedinContactSummaryService.MODEL_OVERRIDE_KEY),
            Map.entry(RateLimiterService.RequestType.SKILL_EXTRACT, SkillExtractionService.MODEL_OVERRIDE_KEY)
    );

    /**
     * Per-request-type model override — a dropdown combining BOTH providers' already-configured models
     * (unlike the active-provider engine used by default), letting each generating/classifying request
     * type pin its own provider+model independent of the global active-provider toggle on `/vacancies`.
     * Falls back to that type's normal default (active engine, heaviest- or lightest-first cascade
     * depending on the type) if blank or no longer valid. VERIFY_KEY has no override (400). Consumed
     * from `/prompts` (one widget per prompt-owning request type, `model-override-widget.js`) rather
     * than from this controller's own `/llm-config` page — this endpoint itself is UI-agnostic.
     */
    @GetMapping("/api/llm-config/model-override/{type}")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getModelOverride(@PathVariable RateLimiterService.RequestType type) {
        String key = MODEL_OVERRIDE_KEYS.get(type);
        if (key == null) return ResponseEntity.badRequest().build();

        // GEMINI models are deduplicated by name across the free/paid tiers — the override picks a MODEL,
        // not a tier: which key a call actually uses is resolved at call time by LLMGeminiEngine#isFreeModel
        // (never by anything stored in the override), and free/paid are meant to be the same model under the
        // same name, just with independent keys/rate limits. A name configured in only ONE of the two tiers
        // is flagged "mismatched" so `/llm-config` can highlight it red — that pairing is presumably
        // incomplete, not intentional.
        List<String> freeGeminiModels = modelsFromCsv(LLMGeminiEngine.FREE_MODELS_KEY);
        List<String> paidGeminiModels = modelsFromCsv(LLMGeminiEngine.MODELS_KEY);
        LinkedHashSet<String> geminiModelNames = new LinkedHashSet<>(freeGeminiModels);
        geminiModelNames.addAll(paidGeminiModels);

        List<Map<String, String>> models = new ArrayList<>();
        geminiModelNames.forEach(m -> {
            boolean mismatched = freeGeminiModels.contains(m) != paidGeminiModels.contains(m);
            models.add(Map.of("provider", "GEMINI", "model", m, "mismatched", String.valueOf(mismatched)));
        });
        modelsFromCsv(LLMOllamaEngine.MODELS_KEY).forEach(m -> models.add(Map.of("provider", "OLLAMA", "model", m, "mismatched", "false")));

        String currentValue = key.endsWith("_model_override")
                ? modelOverrideManager.findValueByKey(key).orElse("")
                : jsPropertyManager.findById(key).map(JsProperty::getValue).orElse("");
        String[] sel = RateLimiterService.splitModelOverride(currentValue);
        Map<String, Object> response = new HashMap<>();
        response.put("models", models);
        response.put("selectedProvider", sel[0]);
        response.put("selectedModel", sel[1]);
        // CV_MATCH's cascade-preview slider (see llm-config.js#renderCascadeSlider) must never trust the
        // stored GEMINI cascade order blindly — re-derive heaviest-first from actual gemini-model-pricing.properties
        // via ModelTakerManager on every load, so a stale/manually-reordered cascade can't mislead the preview.
        // Mirrors LLMGeminiEngine#configuredModels(): free tier's own heaviest-first order, then paid's.
        if (type == RateLimiterService.RequestType.CV_MATCH) {
            List<String> freeCascade = new ArrayList<>(modelTakerManager.orderWeakestToStrongest(modelsFromCsv(LLMGeminiEngine.FREE_MODELS_KEY)));
            Collections.reverse(freeCascade);
            List<String> paidCascade = new ArrayList<>(modelTakerManager.orderWeakestToStrongest(modelsFromCsv(LLMGeminiEngine.MODELS_KEY)));
            Collections.reverse(paidCascade);
            List<String> geminiCascade = new ArrayList<>(freeCascade);
            geminiCascade.addAll(paidCascade);
            response.put("geminiCascade", geminiCascade);
        }
        // "Use only paid model" toggle — LINKEDIN_CHAT_REPLY only, see LinkedinChatReplyService#PAID_ONLY_KEY.
        if (type == RateLimiterService.RequestType.LINKEDIN_CHAT_REPLY) {
            boolean paidOnly = jsPropertyManager.findById(LinkedinChatReplyService.PAID_ONLY_KEY)
                    .map(JsProperty::getValue).map(Boolean::parseBoolean).orElse(false);
            response.put("paidOnly", paidOnly);
        }
        // "Use embedding (RAG)" toggle — CV_MATCH only, see CvMatchService#RAG_ENABLED_KEY.
        if (type == RateLimiterService.RequestType.CV_MATCH) {
            boolean useRag = jsPropertyManager.findById(CvMatchService.RAG_ENABLED_KEY)
                    .map(JsProperty::getValue).map(Boolean::parseBoolean).orElse(false);
            response.put("useRag", useRag);
        }
        return ResponseEntity.ok(response);
    }

    @PutMapping("/api/llm-config/model-override/{type}")
    @ResponseBody
    public ResponseEntity<Void> saveModelOverride(@PathVariable RateLimiterService.RequestType type, @RequestBody Map<String, String> body) {
        String key = MODEL_OVERRIDE_KEYS.get(type);
        if (key == null) return ResponseEntity.badRequest().build();
        String provider = String.valueOf(body.getOrDefault("provider", "")).trim();
        String model = String.valueOf(body.getOrDefault("model", "")).trim();
        String composite = (provider.isEmpty() || model.isEmpty()) ? "" : provider + "|" + model;
        if (key.endsWith("_model_override")) {
            modelOverrideManager.save(key, composite);
        } else {
            jsPropertyManager.save(new JsProperty(key, composite));
        }
        // "Use only paid model" toggle — LINKEDIN_CHAT_REPLY only, see LinkedinChatReplyService#PAID_ONLY_KEY.
        if (type == RateLimiterService.RequestType.LINKEDIN_CHAT_REPLY && body.containsKey("paidOnly")) {
            jsPropertyManager.save(new JsProperty(LinkedinChatReplyService.PAID_ONLY_KEY,
                    String.valueOf(Boolean.parseBoolean(body.get("paidOnly")))));
        }
        // "Use embedding (RAG)" toggle — CV_MATCH only, see CvMatchService#RAG_ENABLED_KEY.
        if (type == RateLimiterService.RequestType.CV_MATCH && body.containsKey("useRag")) {
            jsPropertyManager.save(new JsProperty(CvMatchService.RAG_ENABLED_KEY,
                    String.valueOf(Boolean.parseBoolean(body.get("useRag")))));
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
            String id = rateLimiterService.enqueuePersisted(RateLimiterService.RequestType.VERIFY_KEY,
                    Map.of("apiKey", apiKey, "source", "webapp:LlmConfigController#verify (/llm-config paid-tier key verify)"));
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
            if (!models.isEmpty()) {
                jsPropertyManager.save(new JsProperty(LLMOllamaEngine.BASE_URL_KEY, baseUrl));
                jsPropertyManager.save(new JsProperty(LLMOllamaEngine.VERIFIED_MODELS_KEY, String.join(",", models)));
            }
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
        boolean free = "free".equals(payload.get("tier"));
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

        if (!modelNames.isEmpty()) {
            // Remember the key + full catalog as soon as verification succeeds — the picker survives
            // a page reload and future visits without burning another verify-key quota slot. Tagged
            // "tier=free" (see #verifyGeminiFree) persists into the free-tier keys instead.
            String apiKeyKey = free ? LLMGeminiEngine.FREE_API_KEY_KEY : LLMGeminiEngine.API_KEY_KEY;
            String verifiedModelsKey = free ? LLMGeminiEngine.FREE_VERIFIED_MODELS_KEY : LLMGeminiEngine.VERIFIED_MODELS_KEY;
            jsPropertyManager.save(new JsProperty(apiKeyKey, apiKey));
            jsPropertyManager.save(new JsProperty(verifiedModelsKey, String.join(",", modelNames)));
        }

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

package com.jobsearcher.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.config.DefaultValuesConfig;
import com.jobsearcher.manager.CandidateSkillManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.manager.ModelOverrideManager;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.service.llm.LLMAbstractEngine;
import com.jobsearcher.service.llm.LlmProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * LLM-based extraction of the candidate's skill list from the Master CV text, behind the "Import from
 * Master CV" button on the {@code /profile} "Skills" tab. Single-shot, user-triggered (not tied to any
 * per-row id like {@link FacebookPostSummaryService}) — same enqueue/poll idiom as
 * {@link KnowledgeBankCombineService}'s combine preview: {@link RateLimiterService#enqueuePersisted(RateLimiterService.RequestType, Map)}
 * returns an id, the caller polls for the result. On success, the extracted names are added straight
 * into {@link CandidateSkillManager} (deduped, additive — see {@link CandidateSkillManager#addAllDeduped}),
 * so there's nothing further for the controller to persist.
 */
@Service
public class SkillExtractionService {

    private static final Logger log = LoggerFactory.getLogger(SkillExtractionService.class);

    /** {@code js_properties} key for the Master CV text — duplicated from {@code ProfileController}, same convention as every other prompt-driven service reading it. */
    private static final String PROFILE_TEXT_KEY = "candidate_profile_text";

    public static final String PROMPT_KEY = "candidate_skill_extraction_prompt";

    /** Per-request-type model override for skill extraction — {@code "PROVIDER|MODEL"} composite (see {@link RateLimiterService#splitModelOverride}), resolved and fixed into the queue payload at enqueue time. Configured on {@code /llm-config} and on the "Skills" tab itself. */
    public static final String MODEL_OVERRIDE_KEY = "candidate_skill_extraction_model_override";

    private static final Pattern CODE_FENCE = Pattern.compile("```(?:json)?\\s*([\\s\\S]*?)\\s*```");

    private final JsPropertyManager jsPropertyManager;
    private final ModelOverrideManager modelOverrideManager;
    private final RateLimiterService rateLimiterService;
    private final DefaultValuesConfig defaultValuesConfig;
    private final CandidateSkillManager candidateSkillManager;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public SkillExtractionService(JsPropertyManager jsPropertyManager, ModelOverrideManager modelOverrideManager,
                                   RateLimiterService rateLimiterService, DefaultValuesConfig defaultValuesConfig,
                                   CandidateSkillManager candidateSkillManager) {
        this.jsPropertyManager = jsPropertyManager;
        this.modelOverrideManager = modelOverrideManager;
        this.rateLimiterService = rateLimiterService;
        this.defaultValuesConfig = defaultValuesConfig;
        this.candidateSkillManager = candidateSkillManager;
        rateLimiterService.registerHandler(RateLimiterService.RequestType.SKILL_EXTRACT, this::runExtract);
    }

    /** Enqueues an extraction run over whatever Master CV text is currently saved — returns an id to poll via {@link RateLimiterService#pollResult}. */
    public String enqueueExtract() {
        Map<String, String> payload = new HashMap<>();
        payload.put("source", "webapp:SkillExtractionService#enqueueExtract (\"Import from Master CV\" button on the /profile Skills tab)");
        String[] override = RateLimiterService.splitModelOverride(
                modelOverrideManager.findValueByKey(MODEL_OVERRIDE_KEY).orElse(""));
        if (!override[0].isEmpty()) {
            payload.put("llmProvider", override[0]);
            payload.put("llmModel", override[1]);
        }
        return rateLimiterService.enqueuePersisted(RateLimiterService.RequestType.SKILL_EXTRACT, payload);
    }

    private Map<String, Object> runExtract(Map<String, String> payload) throws Exception {
        String masterCv = jsPropertyManager.findById(PROFILE_TEXT_KEY).map(JsProperty::getValue).orElse("");
        if (masterCv.isBlank()) {
            throw new IllegalStateException("Master CV is empty — write it on the Master CV tab first");
        }

        LLMAbstractEngine engine = payload.containsKey("llmProvider")
                ? rateLimiterService.getEngine(LlmProvider.valueOf(payload.get("llmProvider")))
                : rateLimiterService.getEngine();
        if (!engine.isConfigured()) {
            throw new IllegalStateException(engine.getProviderId() + " is not configured on /llm-config");
        }
        String model = payload.getOrDefault("llmModel", "");

        String promptTemplate = jsPropertyManager.findById(PROMPT_KEY).map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(defaultValuesConfig.getCandidateSkillExtractionPrompt());
        String fullPrompt = promptTemplate + "\n\nMASTER CV:\n" + masterCv;

        log.info("Skill extraction: computing via {}", engine.getProviderId());
        LLMAbstractEngine.LlmAnswer answer = engine.submitFromWithModel(fullPrompt, model);

        List<String> skills = parseSkills(answer.text());
        if (skills.isEmpty()) {
            throw new IllegalStateException("Model response had no skills");
        }
        int added = candidateSkillManager.addAllDeduped(skills);
        log.info("Skill extraction: {} skill(s) extracted, {} new", skills.size(), added);
        return Map.of("extracted", skills.size(), "added", added);
    }

    private List<String> parseSkills(String rawText) {
        String jsonText = rawText == null ? "" : rawText.trim();
        Matcher fence = CODE_FENCE.matcher(jsonText);
        if (fence.find()) jsonText = fence.group(1).trim();

        JsonNode node;
        try {
            node = objectMapper.readTree(jsonText);
        } catch (Exception e) {
            throw new IllegalStateException("Could not parse skill list from model response", e);
        }
        JsonNode skillsNode = node.get("skills");
        List<String> result = new ArrayList<>();
        if (skillsNode != null && skillsNode.isArray()) {
            skillsNode.forEach(n -> {
                String text = n.asText("").trim();
                if (!text.isEmpty()) result.add(text);
            });
        }
        return result;
    }
}

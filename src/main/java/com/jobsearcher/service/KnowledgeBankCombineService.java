package com.jobsearcher.service;

import com.jobsearcher.config.DefaultValuesConfig;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.manager.KnowledgeBankManager;
import com.jobsearcher.manager.ModelOverrideManager;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.model.KnowledgeBankEntry;
import com.jobsearcher.service.llm.LLMAbstractEngine;
import com.jobsearcher.service.llm.LlmProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * LLM-assisted merge behind the {@code /profile} Knowledge Bank "Combine" bulk action, split into two
 * steps so the candidate can review/edit the synthesized text before anything is written:
 * <ol>
 *   <li>{@link #enqueuePreview}/{@link #runPreview} — takes 2+ confirmed rows (possibly describing
 *   different skills — the candidate types the resulting skill name in the combine dialog) and asks the
 *   model to synthesize their descriptions into one coherent fact under that name. Read-only: no DB
 *   writes. Enqueue/poll like every other LLM call in this app
 *   ({@link RateLimiterService.RequestType#KB_COMBINE}) — see
 *   {@code KnowledgeBankController#previewCombine}/{@code #pollCombine}.</li>
 *   <li>{@link #confirmCombine} — synchronous, no LLM call: takes the (possibly candidate-edited)
 *   merged text from step 1 and hands it to {@link KnowledgeBankManager#combine} to file the new
 *   {@code COMBINED} row and deprecate the sources. Also renames any leftover mentions of the
 *   merged-away skill names in the Master CV text (see {@link #renameSkillInMasterCv}), since those are
 *   otherwise silently orphaned. See {@code KnowledgeBankController#confirmCombine}.</li>
 * </ol>
 */
@Service
public class KnowledgeBankCombineService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeBankCombineService.class);

    /** {@code js_properties} key for the Master CV text — duplicated from {@code ProfileController}, same convention as {@code CvGenerationService}/{@code CoverLetterGenerationService}. */
    public static final String PROFILE_TEXT_KEY = "candidate_profile_text";

    /** `js_properties` key holding the KB-combine prompt text — user-editable on `/prompts`, falling back to {@code default-values.yml}'s {@code kb_combine_prompt} ({@link DefaultValuesConfig#getKbCombinePrompt()}) when unset/blank. */
    public static final String PROMPT_KEY = "kb_combine_prompt";

    /** Per-request-type model override for KB combine — {@code "PROVIDER|MODEL"} composite (see {@link RateLimiterService#splitModelOverride}), resolved and fixed into the queue payload at enqueue time. */
    public static final String MODEL_OVERRIDE_KEY = "kb_combine_model_override";

    private final RateLimiterService rateLimiterService;
    private final KnowledgeBankManager knowledgeBankManager;
    private final JsPropertyManager jsPropertyManager;
    private final ModelOverrideManager modelOverrideManager;
    private final DefaultValuesConfig defaultValuesConfig;

    public KnowledgeBankCombineService(RateLimiterService rateLimiterService, KnowledgeBankManager knowledgeBankManager,
                                        JsPropertyManager jsPropertyManager, ModelOverrideManager modelOverrideManager,
                                        DefaultValuesConfig defaultValuesConfig) {
        this.rateLimiterService = rateLimiterService;
        this.knowledgeBankManager = knowledgeBankManager;
        this.jsPropertyManager = jsPropertyManager;
        this.modelOverrideManager = modelOverrideManager;
        this.defaultValuesConfig = defaultValuesConfig;
        rateLimiterService.registerHandler(RateLimiterService.RequestType.KB_COMBINE, this::runPreview);
    }

    /** Enqueues a preview merge of {@code ids} under the candidate-typed {@code resultSkill} — the caller ({@code KnowledgeBankController#previewCombine}) has already validated there are 2+ ids and that {@code resultSkill} is a single space-free token. Nothing is written yet; poll for {@code mergedText} and pass it (as-is or edited) to {@link #confirmCombine}. */
    public String enqueuePreview(List<Long> ids, String resultSkill) {
        String joined = ids.stream().map(String::valueOf).collect(Collectors.joining(","));
        Map<String, String> payload = new HashMap<>();
        payload.put("ids", joined);
        payload.put("resultSkill", resultSkill);
        payload.put("source", "webapp:KnowledgeBankCombineService#enqueuePreview (Knowledge Bank \"combine entries\" preview)");
        String[] override = RateLimiterService.splitModelOverride(
                modelOverrideManager.findValueByKey(MODEL_OVERRIDE_KEY).orElse(""));
        if (!override[0].isEmpty()) {
            payload.put("llmProvider", override[0]);
            payload.put("llmModel", override[1]);
        }
        return rateLimiterService.enqueuePersisted(RateLimiterService.RequestType.KB_COMBINE, payload);
    }

    private Map<String, Object> runPreview(Map<String, String> payload) throws Exception {
        List<Long> ids = parseIds(payload.get("ids"));
        String resultSkill = payload.get("resultSkill");
        List<KnowledgeBankEntry> entries = knowledgeBankManager.findByIds(ids);
        if (entries.size() < 2) {
            throw new IllegalStateException("Not enough entries left to combine (one or more were deleted in the meantime)");
        }

        String prompt = buildPrompt(entries, resultSkill);
        LLMAbstractEngine engine = payload.containsKey("llmProvider")
                ? rateLimiterService.getEngine(LlmProvider.valueOf(payload.get("llmProvider")))
                : rateLimiterService.getEngine();
        String preferredModel = payload.getOrDefault("llmModel", "");
        log.info("KB combine: LLM request merging {} entries into skill '{}'", entries.size(), resultSkill);
        String merged = engine.submitFrom(prompt, preferredModel, true).trim();

        return Map.of("mergedText", merged);
    }

    /**
     * Synchronous, no LLM call: files {@code mergedText} (the preview from {@link #runPreview}, as-is
     * or edited by the candidate) under {@code resultSkill} via {@link KnowledgeBankManager#combine},
     * then sweeps the Master CV text. The caller ({@code KnowledgeBankController#confirmCombine}) has
     * already validated {@code ids}/{@code resultSkill}/{@code mergedText} are non-blank/well-formed.
     */
    public Map<String, Object> confirmCombine(List<Long> ids, String resultSkill, String mergedText) {
        List<KnowledgeBankEntry> entries = knowledgeBankManager.findByIds(ids);
        if (entries.size() < 2) {
            throw new IllegalStateException("Not enough entries left to combine (one or more were deleted in the meantime)");
        }
        KnowledgeBankEntry combined = knowledgeBankManager.combine(entries, mergedText, resultSkill);
        renameSkillInMasterCv(entries, resultSkill);
        return Map.of(
                "id", combined.getId(),
                "project", combined.getProject(),
                "skill", combined.getSkill(),
                "description", combined.getDescription()
        );
    }

    private List<Long> parseIds(String joined) {
        List<Long> ids = new ArrayList<>();
        for (String s : joined.split(",")) {
            ids.add(Long.valueOf(s));
        }
        return ids;
    }

    /**
     * The merged-away entries' original skill names (case-insensitively distinct, excluding whatever
     * already matches {@code resultSkill}) may still be referenced in the Master CV text via the '&'
     * autocomplete mention or a manual {@code **skill**} bold — both would otherwise dangle after their
     * knowledge-bank row is deprecated. Best-effort: swaps every such mention over to {@code resultSkill}
     * and saves, or leaves the Master CV untouched if nothing matched.
     */
    private void renameSkillInMasterCv(List<KnowledgeBankEntry> entries, String resultSkill) {
        Set<String> oldSkills = entries.stream()
                .map(KnowledgeBankEntry::getSkill)
                .filter(s -> s != null && !s.isBlank() && !s.equalsIgnoreCase(resultSkill))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (oldSkills.isEmpty()) return;

        String profileText = jsPropertyManager.findById(PROFILE_TEXT_KEY).map(JsProperty::getValue).orElse("");
        if (profileText.isBlank()) return;

        String updated = profileText;
        for (String oldSkill : oldSkills) {
            updated = MasterCvSkillMentions.replace(updated, oldSkill, resultSkill);
        }
        if (!updated.equals(profileText)) {
            jsPropertyManager.save(new JsProperty(PROFILE_TEXT_KEY, updated));
            log.info("KB combine: renamed Master CV mentions of {} to '{}'", oldSkills, resultSkill);
        }
    }

    private String buildPrompt(List<KnowledgeBankEntry> entries, String resultSkill) {
        String basePrompt = jsPropertyManager.findById(PROMPT_KEY).map(JsProperty::getValue)
                .filter(v -> !v.isBlank()).orElse(defaultValuesConfig.getKbCombinePrompt());
        StringBuilder sb = new StringBuilder(basePrompt);
        sb.append("\n\nRESULTING SKILL: ").append(nullSafe(resultSkill));
        for (int i = 0; i < entries.size(); i++) {
            KnowledgeBankEntry e = entries.get(i);
            String text = e.getAiAssistantResult() != null && !e.getAiAssistantResult().isBlank()
                    ? e.getAiAssistantResult() : e.getDescription();
            sb.append("\n\nNOTE ").append(i + 1).append(" (project: ").append(nullSafe(e.getProject()))
                    .append(", original skill: ").append(nullSafe(e.getSkill())).append("):\n")
                    .append(PromptSafety.wrapUntrusted(text));
            if (e.getVacancyText() != null && !e.getVacancyText().isBlank()) {
                sb.append("\nVACANCY for this note:\n").append(PromptSafety.wrapUntrusted(e.getVacancyText()));
            }
        }
        return sb.toString();
    }

    private String nullSafe(String s) {
        return s == null ? "" : s;
    }
}

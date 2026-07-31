package com.jobsearcher.service;

import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.manager.KnowledgeBankManager;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * LLM-assisted merge behind the {@code /profile} Knowledge Bank "Combine" bulk action: takes 2+
 * confirmed rows (possibly describing different skills — the candidate types the resulting skill name
 * in the combine dialog) and asks the model to synthesize their descriptions into one coherent fact
 * under that name, then hands the result to {@link KnowledgeBankManager#combine} to file the new
 * {@code COMBINED} row and deprecate the sources. Also renames any leftover mentions of the merged-away
 * skill names in the Master CV text (see {@link #renameSkillInMasterCv}), since those are otherwise
 * silently orphaned. Enqueue/poll like every other LLM call in this app
 * ({@link RateLimiterService.RequestType#KB_COMBINE}) — see
 * {@code KnowledgeBankController#combine}/{@code #pollCombine}.
 */
@Service
public class KnowledgeBankCombineService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeBankCombineService.class);

    /** {@code js_properties} key for the Master CV text — duplicated from {@code ProfileController}, same convention as {@code CvGenerationService}/{@code CoverLetterGenerationService}. */
    public static final String PROFILE_TEXT_KEY = "candidate_profile_text";

    private static final String PROMPT = "You are helping consolidate a candidate's knowledge bank of "
            + "project/skill facts used to enrich vacancy-tailored CVs. Below are two or more separate "
            + "notes describing the candidate's experience, each possibly from a different project and "
            + "originally filed under a different (but related) skill name — the candidate has decided to "
            + "merge them all under one resulting skill. Merge them into a single, coherent description "
            + "that preserves every concrete fact from all of them, without repeating yourself. Reply with "
            + "only the merged description text — no preamble, no markdown, no labels.";

    /** Per-request-type model override for KB combine — {@code "PROVIDER|MODEL"} composite (see {@link RateLimiterService#splitModelOverride}), resolved and fixed into the queue payload at enqueue time. */
    public static final String MODEL_OVERRIDE_KEY = "kb_combine_model_override";

    private final RateLimiterService rateLimiterService;
    private final KnowledgeBankManager knowledgeBankManager;
    private final JsPropertyManager jsPropertyManager;

    public KnowledgeBankCombineService(RateLimiterService rateLimiterService, KnowledgeBankManager knowledgeBankManager,
                                        JsPropertyManager jsPropertyManager) {
        this.rateLimiterService = rateLimiterService;
        this.knowledgeBankManager = knowledgeBankManager;
        this.jsPropertyManager = jsPropertyManager;
        rateLimiterService.registerHandler(RateLimiterService.RequestType.KB_COMBINE, this::runCombine);
    }

    /** Enqueues a combine of {@code ids} under the candidate-typed {@code resultSkill} — the caller ({@code KnowledgeBankController#combine}) has already validated there are 2+ ids and that {@code resultSkill} is a single space-free token. */
    public String enqueueCombine(List<Long> ids, String resultSkill) {
        String joined = ids.stream().map(String::valueOf).collect(Collectors.joining(","));
        Map<String, String> payload = new HashMap<>();
        payload.put("ids", joined);
        payload.put("resultSkill", resultSkill);
        String[] override = RateLimiterService.splitModelOverride(
                jsPropertyManager.findById(MODEL_OVERRIDE_KEY).map(JsProperty::getValue).orElse(""));
        if (!override[0].isEmpty()) {
            payload.put("llmProvider", override[0]);
            payload.put("llmModel", override[1]);
        }
        return rateLimiterService.enqueuePersisted(RateLimiterService.RequestType.KB_COMBINE, payload);
    }

    private Map<String, Object> runCombine(Map<String, String> payload) throws Exception {
        List<Long> ids = new ArrayList<>();
        for (String s : payload.get("ids").split(",")) {
            ids.add(Long.valueOf(s));
        }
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

        KnowledgeBankEntry combined = knowledgeBankManager.combine(entries, merged, resultSkill);
        renameSkillInMasterCv(entries, resultSkill);
        return Map.of(
                "id", combined.getId(),
                "project", combined.getProject(),
                "skill", combined.getSkill(),
                "description", combined.getDescription()
        );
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
            updated = replaceMentions(updated, oldSkill, resultSkill);
        }
        if (!updated.equals(profileText)) {
            jsPropertyManager.save(new JsProperty(PROFILE_TEXT_KEY, updated));
            log.info("KB combine: renamed Master CV mentions of {} to '{}'", oldSkills, resultSkill);
        }
    }

    /** Replaces {@code &oldSkill} (the autocomplete mention — bounded like its own trigger regex, i.e. up to whitespace/'&') and {@code **oldSkill**} (manual bold) with {@code newSkill}, case-insensitively. */
    private String replaceMentions(String text, String oldSkill, String newSkill) {
        String quoted = Pattern.quote(oldSkill);
        String replacement = Matcher.quoteReplacement(newSkill);
        text = Pattern.compile("&" + quoted + "(?=[\\s&]|$)", Pattern.CASE_INSENSITIVE)
                .matcher(text).replaceAll("&" + replacement);
        text = Pattern.compile("\\*\\*" + quoted + "\\*\\*", Pattern.CASE_INSENSITIVE)
                .matcher(text).replaceAll("**" + replacement + "**");
        return text;
    }

    private String buildPrompt(List<KnowledgeBankEntry> entries, String resultSkill) {
        StringBuilder sb = new StringBuilder(PROMPT);
        sb.append("\n\nRESULTING SKILL: ").append(nullSafe(resultSkill));
        for (int i = 0; i < entries.size(); i++) {
            KnowledgeBankEntry e = entries.get(i);
            String text = e.getAiAssistantResult() != null && !e.getAiAssistantResult().isBlank()
                    ? e.getAiAssistantResult() : e.getDescription();
            sb.append("\n\nNOTE ").append(i + 1).append(" (project: ").append(nullSafe(e.getProject()))
                    .append(", original skill: ").append(nullSafe(e.getSkill())).append("):\n")
                    .append(PromptSafety.wrapUntrusted(text));
        }
        return sb.toString();
    }

    private String nullSafe(String s) {
        return s == null ? "" : s;
    }
}

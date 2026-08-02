package com.jobsearcher.web;

import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.manager.KnowledgeBankManager;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.model.KnowledgeBankEntry;
import com.jobsearcher.model.KnowledgeBankSource;
import com.jobsearcher.model.KnowledgeBankStatus;
import com.jobsearcher.service.KnowledgeBankCombineService;
import com.jobsearcher.service.MasterCvSkillMentions;
import com.jobsearcher.service.RateLimiterService;
import org.springframework.http.HttpStatus;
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

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Manual maintenance of the {@code (project, skill) -> description} knowledge bank from the
 * {@code /profile} "Knowledge Bank" tab, plus the {@link #interview} capture endpoint behind the
 * CV-match "interview me about this skill" widget.
 *
 * <p>Both write {@code DRAFT} rows destined for the same {@code KnowledgeBankDialogueService} dialogue
 * driven by {@code KnowledgeBankDialogueController}'s app-wide AI assistant — {@link #upsert} edits in
 * place by (project, skill), {@link #interview} always inserts. The third entry point, the reactive
 * CV-generation chat ({@link com.jobsearcher.service.CvGenerationService#answerClarifications}), is the
 * only one that also files an immediately-confirmed row, because its answer must be usable by the CV
 * regeneration that follows it.
 */
@Controller
public class KnowledgeBankController {

    /** {@code js_properties} key for the Master CV text — duplicated from {@code ProfileController}, same convention as {@code KnowledgeBankCombineService}. */
    private static final String PROFILE_TEXT_KEY = "candidate_profile_text";

    private final KnowledgeBankManager knowledgeBankManager;
    private final JobPostingManager jobPostingManager;
    private final KnowledgeBankCombineService combineService;
    private final RateLimiterService rateLimiterService;
    private final JsPropertyManager jsPropertyManager;

    public KnowledgeBankController(KnowledgeBankManager knowledgeBankManager, JobPostingManager jobPostingManager,
                                    KnowledgeBankCombineService combineService, RateLimiterService rateLimiterService,
                                    JsPropertyManager jsPropertyManager) {
        this.knowledgeBankManager = knowledgeBankManager;
        this.jobPostingManager = jobPostingManager;
        this.combineService = combineService;
        this.rateLimiterService = rateLimiterService;
        this.jsPropertyManager = jsPropertyManager;
    }

    @GetMapping("/api/knowledge-bank")
    @ResponseBody
    public ResponseEntity<List<Map<String, Object>>> list() {
        return ResponseEntity.ok(knowledgeBankManager.findAll().stream().map(this::meta).toList());
    }

    /**
     * Lower-cased skill names already in the bank (any status but {@code SKIPPED}) — the CV-match
     * modal's per-skill pills (see {@code cv-match.js}) use this to fill in solid for a skill the
     * candidate has already answered, instead of showing every extracted skill the same way.
     */
    @GetMapping("/api/knowledge-bank/known-skills")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> knownSkills() {
        return ResponseEntity.ok(Map.of("skills", knowledgeBankManager.findKnownSkillNames()));
    }

    /**
     * Upserts a manually-typed entry (source {@code MANUAL}, no vacancy) — body:
     * {@code {project, skill, description}}. Like the {@link #interview} widget's captures, the row is
     * saved as a {@code DRAFT} "preliminary diagnosis" and goes through the
     * DRAFT → AI-assistant-dialogue → CONFIRMED lifecycle before it counts as a usable fact, rather
     * than being instantly injected into CV-generation prompts. {@link KnowledgeBankEntry#getQuestion()}
     * is filled from the same fixed {@link KnowledgeBankManager#INTERVIEW_QUESTION_TEMPLATE} (no LLM is
     * involved in this call) so the dialogue has a question to anchor on.
     *
     * <p>Unlike {@link #interview}, this is an upsert by (project, skill): the {@code /profile} form
     * relies on re-saving the same pair overwriting in place instead of creating a duplicate.
     *
     * <p>{@code fromGap: true} (sent only by the {@code /profile} "Skill Gap" tab's "Add skill"
     * button, not this endpoint's other callers) stores the row as {@code GAP} instead of {@code DRAFT}
     * — same queue/lifecycle, just flags that this fact originated from a detected skill gap rather
     * than a manually-typed note.
     */
    @PostMapping("/api/knowledge-bank")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> upsert(@RequestBody Map<String, Object> body) {
        String project = asString(body.get("project"));
        String skill = asString(body.get("skill"));
        String description = asString(body.get("description"));
        boolean fromGap = Boolean.TRUE.equals(body.get("fromGap"));
        if (isBlank(project) || isBlank(skill) || isBlank(description)) {
            return ResponseEntity.badRequest().body(Map.of("error", "project, skill and description are all required"));
        }
        String question = String.format(KnowledgeBankManager.INTERVIEW_QUESTION_TEMPLATE, skill);
        KnowledgeBankEntry saved = knowledgeBankManager.upsertDraft(
                project, skill, description, question, KnowledgeBankSource.MANUAL, fromGap);
        return ResponseEntity.ok(meta(saved));
    }

    /**
     * Best-effort "which project is this skill probably from?" lookup behind the CV-match interview
     * widget's Project prefill — {@code {"project": <label or null>}}, never an error: an unknown
     * skill just yields a null project and a blank input.
     */
    @GetMapping("/api/knowledge-bank/suggest-project")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> suggestProject(@RequestParam String skill) {
        Map<String, Object> body = new HashMap<>();
        body.put("project", knowledgeBankManager.suggestProjectForSkill(skill).orElse(null));
        return ResponseEntity.ok(body);
    }

    /**
     * Captures one "preliminary diagnosis" from the CV-match "interview me about this skill" widget
     * — body {@code {jobId, skill, project, projectId?, description}}. No LLM is involved in this
     * call itself (unlike the CV-generation clarification chat, which regenerates the whole CV):
     * this only records a {@code DRAFT} row ({@link KnowledgeBankManager#createDraft}) — the app-wide
     * AI assistant widget ({@code KnowledgeBankDialogueController}) is what runs a follow-up LLM
     * dialogue and turns it into a confirmed fact. {@code projectId} is a best-effort hint, may be
     * absent/null for a free-text "Other" project. The vacancy's description is snapshotted into
     * {@link KnowledgeBankEntry#getVacancyText()} at creation time (best-effort — a missing/blank
     * posting never fails the request, it just leaves the dialogue ungrounded).
     */
    @PostMapping("/api/knowledge-bank/interview")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> interview(@RequestBody Map<String, Object> body) {
        String jobId = asString(body.get("jobId"));
        String skill = asString(body.get("skill"));
        String project = asString(body.get("project"));
        String description = asString(body.get("description"));
        Long projectId = asLong(body.get("projectId"));
        if (isBlank(jobId) || isBlank(skill) || isBlank(project) || isBlank(description)) {
            return ResponseEntity.badRequest().body(
                    Map.of("error", "jobId, skill, project and description are all required"));
        }
        String question = String.format(KnowledgeBankManager.INTERVIEW_QUESTION_TEMPLATE, skill);
        String vacancyText = jobPostingManager.findByJobId(jobId).map(JobPosting::getDescription).orElse(null);
        KnowledgeBankEntry saved = knowledgeBankManager.createDraft(
                project, projectId, skill, description, question,
                KnowledgeBankSource.DIALOGUE, jobId, vacancyText);
        return ResponseEntity.ok(meta(saved));
    }

    private String asString(Object o) {
        return o == null ? null : o.toString();
    }

    private Long asLong(Object o) {
        if (o == null) return null;
        try {
            return Long.valueOf(o.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @DeleteMapping("/api/knowledge-bank/{id}")
    @ResponseBody
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        knowledgeBankManager.delete(id);
        return ResponseEntity.status(HttpStatus.NO_CONTENT).build();
    }

    /** A single token, no whitespace — otherwise the '&' Master CV autocomplete parser (which stops a mention at the first whitespace) could never match it back. */
    private static final java.util.regex.Pattern SKILL_TOKEN = java.util.regex.Pattern.compile("\\S+");

    /**
     * Step 1 of the "Combine" bulk action on {@code /profile}: body {@code {ids: [...], skill: "..."}}
     * — 2+ ids of entries to merge (no longer required to share one skill) plus the resulting skill name
     * the candidate typed in the combine dialog, validated here before enqueueing so a bad selection
     * fails fast with a 400 instead of burning an LLM call. Only asks the LLM to synthesize the merged
     * text and returns it for review — nothing is written yet, see {@link #confirmCombine} for that.
     * Follows the same enqueue/poll idiom as every other LLM call in the app: 202 + id, poll via
     * {@link #pollCombine}.
     */
    @PostMapping("/api/knowledge-bank/combine/preview")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> previewCombine(@RequestBody Map<String, Object> body) {
        Object rawIds = body.get("ids");
        if (!(rawIds instanceof List<?> idList) || idList.size() < 2) {
            return ResponseEntity.badRequest().body(Map.of("error", "Select at least 2 entries to combine"));
        }
        String skill = asString(body.get("skill"));
        if (isBlank(skill)) {
            return ResponseEntity.badRequest().body(Map.of("error", "The resulting skill name is required"));
        }
        skill = skill.trim();
        if (!SKILL_TOKEN.matcher(skill).matches()) {
            return ResponseEntity.badRequest().body(Map.of("error", "The resulting skill name must not contain spaces"));
        }
        List<Long> ids;
        try {
            ids = idList.stream().map(o -> Long.valueOf(o.toString())).toList();
        } catch (NumberFormatException e) {
            return ResponseEntity.badRequest().body(Map.of("error", "ids must all be numeric"));
        }
        List<KnowledgeBankEntry> entries = knowledgeBankManager.findByIds(ids);
        if (entries.size() != ids.size()) {
            return ResponseEntity.badRequest().body(Map.of("error", "One or more selected entries no longer exist"));
        }
        String id = combineService.enqueuePreview(ids, skill);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("id", id));
    }

    @GetMapping("/api/knowledge-bank/combine/poll/{id}")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> pollCombine(@PathVariable String id) {
        return rateLimiterService.pollResult(id)
                .map(r -> {
                    Map<String, Object> respBody = new HashMap<>();
                    respBody.put("status", r.status());
                    if ("DONE".equals(r.status())) {
                        respBody.putAll(r.result());
                    } else if ("FAILED".equals(r.status())) {
                        respBody.put("error", r.error());
                    }
                    return ResponseEntity.ok(respBody);
                })
                .orElse(ResponseEntity.ok(Map.of("status", "PENDING")));
    }

    /**
     * Step 2 of the "Combine" bulk action: body {@code {ids: [...], skill: "...", text: "..."}} — the
     * same ids/skill from step 1 plus the merged text the candidate reviewed (and may have edited) from
     * {@link #previewCombine}'s poll result. Synchronous, no LLM call: files the row and sweeps the
     * Master CV text right away.
     */
    @PostMapping("/api/knowledge-bank/combine/confirm")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> confirmCombine(@RequestBody Map<String, Object> body) {
        Object rawIds = body.get("ids");
        if (!(rawIds instanceof List<?> idList) || idList.size() < 2) {
            return ResponseEntity.badRequest().body(Map.of("error", "Select at least 2 entries to combine"));
        }
        String skill = asString(body.get("skill"));
        if (isBlank(skill)) {
            return ResponseEntity.badRequest().body(Map.of("error", "The resulting skill name is required"));
        }
        skill = skill.trim();
        if (!SKILL_TOKEN.matcher(skill).matches()) {
            return ResponseEntity.badRequest().body(Map.of("error", "The resulting skill name must not contain spaces"));
        }
        String text = asString(body.get("text"));
        if (isBlank(text)) {
            return ResponseEntity.badRequest().body(Map.of("error", "The merged text is required"));
        }
        List<Long> ids;
        try {
            ids = idList.stream().map(o -> Long.valueOf(o.toString())).toList();
        } catch (NumberFormatException e) {
            return ResponseEntity.badRequest().body(Map.of("error", "ids must all be numeric"));
        }
        List<KnowledgeBankEntry> entries = knowledgeBankManager.findByIds(ids);
        if (entries.size() != ids.size()) {
            return ResponseEntity.badRequest().body(Map.of("error", "One or more selected entries no longer exist"));
        }
        return ResponseEntity.ok(combineService.confirmCombine(ids, skill, text.trim()));
    }

    /**
     * Undoes one row of a mistaken {@link #confirmCombine}: flips a single {@code DEPRECATED} row (the
     * "revert" icon next to it in the table) back to {@code CONFIRMED} — synchronous, no LLM call, same
     * as the dialogue widget's confirm/skip writes.
     */
    @PostMapping("/api/knowledge-bank/{id}/revert")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> revert(@PathVariable Long id) {
        KnowledgeBankEntry entry = knowledgeBankManager.findById(id).orElse(null);
        if (entry == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "No knowledge bank entry " + id));
        }
        if (!KnowledgeBankStatus.DEPRECATED.name().equals(entry.getStatus())) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "Entry " + id + " is not deprecated"));
        }
        return ResponseEntity.ok(meta(knowledgeBankManager.revert(id)));
    }

    /**
     * Renames one entry's skill — backs the {@code /profile} Knowledge Bank table's clickable skill
     * pill. Body: {@code {skill}}. If the name actually changed, also sweeps the Master CV text for
     * leftover {@code &oldSkill} mentions / {@code **oldSkill**} bold and rewrites them to the new
     * name (see {@link MasterCvSkillMentions}), same as the "Combine" bulk action already does for its
     * merged-away skills — otherwise those mentions would silently dangle.
     */
    @PutMapping("/api/knowledge-bank/{id}/skill")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> renameSkill(@PathVariable Long id, @RequestBody Map<String, String> body) {
        String newSkill = asString(body.get("skill"));
        if (isBlank(newSkill)) {
            return ResponseEntity.badRequest().body(Map.of("error", "skill is required"));
        }
        newSkill = newSkill.trim();
        if (!SKILL_TOKEN.matcher(newSkill).matches()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Skill name must not contain spaces"));
        }
        KnowledgeBankEntry entry = knowledgeBankManager.findById(id).orElse(null);
        if (entry == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "No knowledge bank entry " + id));
        }
        String oldSkill = entry.getSkill();
        KnowledgeBankEntry updated = knowledgeBankManager.renameSkill(id, newSkill);
        if (oldSkill != null && !oldSkill.isBlank() && !oldSkill.equalsIgnoreCase(newSkill)) {
            renameSkillInMasterCv(oldSkill, newSkill);
        }
        return ResponseEntity.ok(meta(updated));
    }

    private void renameSkillInMasterCv(String oldSkill, String newSkill) {
        String profileText = jsPropertyManager.findById(PROFILE_TEXT_KEY).map(JsProperty::getValue).orElse("");
        if (profileText.isBlank()) return;
        String updated = MasterCvSkillMentions.replace(profileText, oldSkill, newSkill);
        if (!updated.equals(profileText)) {
            jsPropertyManager.save(new JsProperty(PROFILE_TEXT_KEY, updated));
        }
    }

    private boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private Map<String, Object> meta(KnowledgeBankEntry e) {
        Map<String, Object> m = new HashMap<>();
        m.put("id", e.getId());
        m.put("project", e.getProject());
        m.put("skill", e.getSkill());
        m.put("description", e.getDescription());
        m.put("source", e.getSource());
        m.put("jobId", e.getJobId());
        // null = legacy/confirmed (same null-safe convention as GeneratedCv#getStatus), "DRAFT" = pending dialogue.
        m.put("status", e.getStatus());
        m.put("aiAssistantResult", e.getAiAssistantResult());
        m.put("updatedAt", e.getUpdatedAt() == null ? null : e.getUpdatedAt().toString());
        return m;
    }
}

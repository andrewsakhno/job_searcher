package com.jobsearcher.web;

import com.jobsearcher.config.DefaultValuesConfig;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.manager.KnowledgeBankManager;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.model.KnowledgeBankEntry;
import com.jobsearcher.model.KnowledgeBankStatus;
import com.jobsearcher.service.KnowledgeBankDialogueService;
import com.jobsearcher.service.RateLimiterService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseBody;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The app-wide "AI assistant" widget's backend: walks {@code DRAFT} knowledge-bank entries — whichever
 * of the three entry points created them (the CV-match "interview me about this skill" widget, the
 * {@code /profile} MANUAL form, or the CV-generation clarification chat) — through a
 * {@link KnowledgeBankDialogueService} multi-turn dialogue, all finalizing into the same
 * {@link KnowledgeBankEntry#getAiAssistantResult()} column.
 * Follows the same enqueue/poll idiom as {@code CvGenerateController}:
 * {@code POST .../turn} enqueues a turn (202 + id), the client polls {@code GET .../poll/{id}}, and the
 * two terminal actions {@code POST .../confirm} and {@code POST .../skip} are synchronous, no-LLM
 * writes — nothing is ever persisted as a fact except via the candidate's explicit confirm.
 */
@Controller
public class KnowledgeBankDialogueController {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeBankDialogueController.class);

    private final KnowledgeBankManager knowledgeBankManager;
    private final KnowledgeBankDialogueService dialogueService;
    private final RateLimiterService rateLimiterService;
    private final JsPropertyManager jsPropertyManager;
    private final DefaultValuesConfig defaultValuesConfig;

    public KnowledgeBankDialogueController(KnowledgeBankManager knowledgeBankManager,
                                            KnowledgeBankDialogueService dialogueService,
                                            RateLimiterService rateLimiterService,
                                            JsPropertyManager jsPropertyManager,
                                            DefaultValuesConfig defaultValuesConfig) {
        this.knowledgeBankManager = knowledgeBankManager;
        this.dialogueService = dialogueService;
        this.rateLimiterService = rateLimiterService;
        this.jsPropertyManager = jsPropertyManager;
        this.defaultValuesConfig = defaultValuesConfig;
    }

    /**
     * The dialogue prompt as currently in effect — the saved {@code kb_dialogue_prompt} or, when it is
     * absent/blank, the {@code default-values.yml} text (same fallback as
     * {@code KnowledgeBankDialogueService#buildPrompt}). Edited on {@code /cv}.
     */
    @GetMapping("/api/knowledge-bank/dialogue/settings")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getDialogueSettings() {
        String defaultPrompt = defaultValuesConfig.getKbDialoguePrompt();
        String prompt = jsPropertyManager.findById(KnowledgeBankDialogueService.PROMPT_KEY)
                .map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(defaultPrompt);
        return ResponseEntity.ok(Map.of(
                "prompt", prompt,
                "isDefault", prompt.equals(defaultPrompt)
        ));
    }

    @PutMapping("/api/knowledge-bank/dialogue/settings")
    @ResponseBody
    public ResponseEntity<Void> saveDialogueSettings(@RequestBody Map<String, Object> body) {
        jsPropertyManager.save(new JsProperty(KnowledgeBankDialogueService.PROMPT_KEY,
                String.valueOf(body.getOrDefault("prompt", ""))));
        return ResponseEntity.noContent().build();
    }

    /** Backs the "Сбросить к дефолту" button on the dialogue prompt — the `default-values.yml` text, never the saved one. */
    @GetMapping("/api/knowledge-bank/dialogue/settings/default")
    @ResponseBody
    public ResponseEntity<Map<String, String>> getDialogueSettingsDefault() {
        return ResponseEntity.ok(Map.of("prompt", defaultValuesConfig.getKbDialoguePrompt()));
    }

    /**
     * The post-training reinforcement-quiz prompt as currently in effect — same saved-override/default
     * fallback shape as {@link #getDialogueSettings}, just under {@link KnowledgeBankDialogueService#QUIZ_PROMPT_KEY}.
     * Edited on {@code /cv}; only ever consumed on-device (Android's {@code LEARNT} queue), never by this backend.
     */
    @GetMapping("/api/knowledge-bank/quiz/settings")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getQuizSettings() {
        String defaultPrompt = defaultValuesConfig.getKbQuizPrompt();
        String prompt = jsPropertyManager.findById(KnowledgeBankDialogueService.QUIZ_PROMPT_KEY)
                .map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(defaultPrompt);
        return ResponseEntity.ok(Map.of(
                "prompt", prompt,
                "isDefault", prompt.equals(defaultPrompt)
        ));
    }

    @PutMapping("/api/knowledge-bank/quiz/settings")
    @ResponseBody
    public ResponseEntity<Void> saveQuizSettings(@RequestBody Map<String, Object> body) {
        jsPropertyManager.save(new JsProperty(KnowledgeBankDialogueService.QUIZ_PROMPT_KEY,
                String.valueOf(body.getOrDefault("prompt", ""))));
        return ResponseEntity.noContent().build();
    }

    /** Backs the quiz prompt's "Сбросить к дефолту" button — the `default-values.yml` text, never the saved one. */
    @GetMapping("/api/knowledge-bank/quiz/settings/default")
    @ResponseBody
    public ResponseEntity<Map<String, String>> getQuizSettingsDefault() {
        return ResponseEntity.ok(Map.of("prompt", defaultValuesConfig.getKbQuizPrompt()));
    }

    /** The widget's processing queue — draft "preliminary diagnoses" awaiting a dialogue, oldest first. */
    @GetMapping("/api/knowledge-bank/pending")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> pending() {
        List<Map<String, Object>> drafts = knowledgeBankManager.findDraftQueue().stream()
                .map(this::draftMeta)
                .toList();
        Map<String, Object> body = new HashMap<>();
        body.put("drafts", drafts);
        body.put("count", drafts.size());
        return ResponseEntity.ok(body);
    }

    /**
     * Enqueues one dialogue turn. Body {@code {entryId, answer?, skipped?}}: the first call for an
     * entry omits {@code answer}/{@code skipped} to kick the dialogue off; later calls carry the
     * candidate's reply (or {@code skipped:true} for the "can't answer" fallback). 409 if a turn for
     * this entry is already in flight.
     */
    @PostMapping("/api/knowledge-bank/dialogue/turn")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> turn(@RequestBody Map<String, Object> body) {
        Long entryId = asLong(body.get("entryId"));
        if (entryId == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "entryId is required"));
        }
        KnowledgeBankEntry entry = knowledgeBankManager.findById(entryId).orElse(null);
        if (entry == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "No knowledge bank entry " + entryId));
        }
        if (!isResumable(entry)) {
            log.warn("AI assistant: turn request for entry {} rejected — status {} is not resumable", entryId, entry.getStatus());
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "Entry " + entryId + " is not a pending draft"));
        }
        if (dialogueService.isTurnQueued(entryId)) {
            log.warn("AI assistant: turn request for entry {} rejected — a turn is already in flight", entryId);
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "A turn for this entry is already in progress"));
        }
        Object answerObj = body.get("answer");
        String answer = answerObj == null ? null : answerObj.toString();
        boolean skipped = Boolean.TRUE.equals(body.get("skipped"));
        String id = dialogueService.enqueueTurn(entryId, answer, skipped);
        log.info("AI assistant: enqueued turn {} for entry {} (answer={}, skipped={})", id, entryId,
                answer == null ? "<none>" : "\"" + answer + "\"", skipped);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("id", id));
    }

    @GetMapping("/api/knowledge-bank/dialogue/poll/{id}")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> poll(@PathVariable String id) {
        return rateLimiterService.pollResult(id)
                .map(r -> {
                    Map<String, Object> body = new HashMap<>();
                    body.put("status", r.status());
                    if ("DONE".equals(r.status())) {
                        body.putAll(r.result());
                        log.info("AI assistant: poll {} -> DONE, result={}", id, r.result());
                    } else if ("NEEDS_INPUT".equals(r.status())) {
                        body.put("entryId", r.result().get("entryId"));
                        body.put("question", r.result().get("question"));
                        log.info("AI assistant: poll {} -> NEEDS_INPUT, entryId={}, question=\"{}\"", id, r.result().get("entryId"), r.result().get("question"));
                    } else {
                        body.put("error", r.error());
                        log.warn("AI assistant: poll {} -> {}, error={}", id, r.status(), r.error());
                    }
                    return ResponseEntity.ok(body);
                })
                .orElse(ResponseEntity.ok(Map.of("status", "PENDING")));
    }

    /**
     * The one synchronous, no-LLM write in this flow — the candidate's explicit confirmation of the
     * (possibly edited) proposed summary. Body {@code {entryId, finalText}}.
     */
    @PostMapping("/api/knowledge-bank/dialogue/confirm")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> confirm(@RequestBody Map<String, Object> body) {
        Long entryId = asLong(body.get("entryId"));
        Object finalTextObj = body.get("finalText");
        String finalText = finalTextObj == null ? null : finalTextObj.toString();
        if (entryId == null || finalText == null || finalText.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "entryId and finalText are required"));
        }
        if (knowledgeBankManager.findById(entryId).isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "No knowledge bank entry " + entryId));
        }
        log.info("AI assistant: confirming entry {} with finalText=\"{}\"", entryId, finalText);
        KnowledgeBankEntry entry = knowledgeBankManager.finalizeDialogue(entryId, finalText);
        return ResponseEntity.ok(draftMeta(entry));
    }

    /**
     * The candidate's explicit "skip this whole interview" action — as opposed to {@link #confirm},
     * this never writes {@link KnowledgeBankEntry#getAiAssistantResult()}; it just marks the entry
     * {@code SKIPPED} so it stops appearing in the widget's queue and is permanently excluded from
     * CV-generation prompts. Body {@code {entryId}}.
     */
    @PostMapping("/api/knowledge-bank/dialogue/skip")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> skip(@RequestBody Map<String, Object> body) {
        Long entryId = asLong(body.get("entryId"));
        if (entryId == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "entryId is required"));
        }
        KnowledgeBankEntry entry = knowledgeBankManager.findById(entryId).orElse(null);
        if (entry == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "No knowledge bank entry " + entryId));
        }
        if (!isResumable(entry)) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "Entry " + entryId + " is not a pending draft"));
        }
        log.info("AI assistant: candidate skipped entry {} (status was {})", entryId, entry.getStatus());
        KnowledgeBankEntry saved = knowledgeBankManager.skip(entryId);
        return ResponseEntity.ok(draftMeta(saved));
    }

    /**
     * {@code DRAFT}/{@code GAP} (not started) or {@code IN_PROGRESS} (unfinished chat) — all resumable
     * via {@code turn}/{@code skip}.
     */
    private boolean isResumable(KnowledgeBankEntry entry) {
        return KnowledgeBankStatus.DRAFT.name().equals(entry.getStatus())
                || KnowledgeBankStatus.GAP.name().equals(entry.getStatus())
                || KnowledgeBankStatus.IN_PROGRESS.name().equals(entry.getStatus());
    }

    private Long asLong(Object o) {
        if (o == null) return null;
        try {
            return Long.valueOf(o.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Map<String, Object> draftMeta(KnowledgeBankEntry e) {
        Map<String, Object> m = new HashMap<>();
        m.put("id", e.getId());
        m.put("project", e.getProject());
        m.put("skill", e.getSkill());
        m.put("jobId", e.getJobId());
        m.put("description", e.getDescription());
        m.put("status", e.getStatus());
        m.put("aiAssistantResult", e.getAiAssistantResult());
        // Raw JSON array string ([{"role","text","skipped"}, ...]) — the frontend parses it directly
        // to replay history when the candidate reopens an IN_PROGRESS (unfinished) chat.
        m.put("dialogueTranscript", e.getDialogueTranscript());
        m.put("updatedAt", e.getUpdatedAt() == null ? null : e.getUpdatedAt().toString());
        return m;
    }
}

package com.jobsearcher.manager;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jobsearcher.model.KnowledgeBankEntry;
import com.jobsearcher.model.KnowledgeBankSource;
import com.jobsearcher.model.KnowledgeBankStatus;
import com.jobsearcher.repository.KnowledgeBankEntryRepository;
import com.jobsearcher.service.TextOverlap;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Component
public class KnowledgeBankManager {

    /**
     * The fixed question stored on entries captured without any LLM involvement — the CV-match
     * "interview me about this skill" widget (skill comes from the vacancy's extracted
     * {@code requiredSkills}) and the {@code /profile} MANUAL form (skill typed by hand); in both cases
     * the candidate simply types their answer. Keeps
     * {@link KnowledgeBankEntry#getQuestion()} populated consistently with the CV-generation flow
     * (whose questions the LLM writes), while staying recognizably templated.
     * Format argument: the skill.
     */
    public static final String INTERVIEW_QUESTION_TEMPLATE = "Describe your experience with %s.";

    private final KnowledgeBankEntryRepository repository;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public KnowledgeBankManager(KnowledgeBankEntryRepository repository) {
        this.repository = repository;
    }

    /**
     * Inserts or updates the entry for {@code (project, skill, jobId)} (case-insensitive on
     * project/skill) — this is what lets the bank be "reformed" by re-answering the same project/skill
     * for the same vacancy: the newer description replaces the older one instead of piling up
     * duplicates, while a different vacancy's answer to the same (project, skill) pair gets its own row.
     * Leaves {@link KnowledgeBankEntry#getStatus()} untouched, so a newly-created row counts as
     * confirmed immediately (the {@code status IS NULL} convention) — the only remaining caller is the
     * reactive CV-generation clarification chat, whose answer must be usable by the regeneration that
     * runs right after it and therefore cannot wait for a dialogue. Everything destined for the
     * AI-assistant dialogue goes through {@link #createDraft} or {@link #upsertDraft} instead.
     */
    @Transactional
    public KnowledgeBankEntry upsert(String project, String skill, String description, String question,
                                      KnowledgeBankSource source, String jobId) {
        LocalDateTime now = LocalDateTime.now();
        KnowledgeBankEntry entry = repository.findByProjectIgnoreCaseAndSkillIgnoreCaseAndJobId(project, skill, jobId)
                .map(existing -> {
                    existing.setDescription(description);
                    existing.setQuestion(question);
                    existing.setSource(source.name());
                    existing.setJobId(jobId);
                    existing.setUpdatedAt(now);
                    return existing;
                })
                .orElseGet(() -> new KnowledgeBankEntry(project, skill, description, question, source.name(), jobId, now, now));
        return repository.save(entry);
    }

    /** The whole bank incl. unconfirmed drafts, grouped by project then skill — the {@code /profile} admin list. */
    @Transactional(readOnly = true)
    public List<KnowledgeBankEntry> findAll() {
        return repository.findAllByOrderByProjectAscSkillAsc();
    }

    /** Finalized facts only ({@code CONFIRMED} or legacy null status) — injected into every future CV generation prompt. */
    @Transactional(readOnly = true)
    public List<KnowledgeBankEntry> findAllConfirmed() {
        return repository.findAllConfirmedOrderByProjectAscSkillAsc(KnowledgeBankStatus.CONFIRMED.name());
    }

    /** The dialogue history for one vacancy, oldest first — for the chat widget's "previous rounds" thread. */
    @Transactional(readOnly = true)
    public List<KnowledgeBankEntry> findByJobId(String jobId) {
        return repository.findByJobIdOrderByUpdatedAtAsc(jobId);
    }

    /**
     * Lower-cased, trimmed skill names the candidate has already said something about — every status
     * except {@link KnowledgeBankStatus#SKIPPED} (an explicit decline is not "already covered"). Backs
     * the CV-match modal's skill pills (see {@code cv-match.js}), which fill in solid once the skill is
     * already in the bank instead of prompting for another interview.
     */
    @Transactional(readOnly = true)
    public java.util.Set<String> findKnownSkillNames() {
        java.util.Set<String> result = new java.util.HashSet<>();
        for (KnowledgeBankEntry entry : findAll()) {
            if (KnowledgeBankStatus.SKIPPED.name().equals(entry.getStatus())) continue;
            if (entry.getSkill() == null) continue;
            result.add(entry.getSkill().trim().toLowerCase(java.util.Locale.ROOT));
        }
        return result;
    }

    /**
     * Distinct skill names across the whole bank for the Master CV textarea's {@code '&'}-triggered
     * autocomplete — deduped case-insensitively (keeping the first-seen casing) so near-duplicates like
     * {@code ".NET"}/{@code ".net"}/{@code ".Net"} collapse to a single suggestion instead of each
     * appearing as its own entry.
     */
    @Transactional(readOnly = true)
    public List<String> findDistinctSkillNames() {
        java.util.Map<String, String> byLowerCase = new java.util.LinkedHashMap<>();
        for (String skill : repository.findDistinctSkills()) {
            if (skill == null || skill.isBlank()) continue;
            String trimmed = skill.trim();
            byLowerCase.putIfAbsent(trimmed.toLowerCase(java.util.Locale.ROOT), trimmed);
        }
        return byLowerCase.values().stream().sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    @Transactional(readOnly = true)
    public Optional<KnowledgeBankEntry> findById(Long id) {
        return repository.findById(id);
    }

    /** Entries by id for the {@code /profile} "Combine" bulk action — missing/deleted ids are silently dropped, so callers must check the returned size against the requested one. */
    @Transactional(readOnly = true)
    public List<KnowledgeBankEntry> findByIds(List<Long> ids) {
        return repository.findAllById(ids);
    }

    /**
     * The widget's processing queue: draft "preliminary diagnosis" rows awaiting a dialogue, plus
     * {@code IN_PROGRESS} rows whose dialogue was started but not finished — both are resumable from
     * the same {@code turn}/{@code skip} endpoints, oldest first.
     */
    @Transactional(readOnly = true)
    public List<KnowledgeBankEntry> findDraftQueue() {
        return repository.findByStatusInOrderByCreatedAtAsc(
                List.of(KnowledgeBankStatus.DRAFT.name(), KnowledgeBankStatus.IN_PROGRESS.name(),
                        KnowledgeBankStatus.GAP.name()));
    }

    /**
     * Flips a {@code DRAFT}/{@code GAP} entry to {@link KnowledgeBankStatus#IN_PROGRESS} the moment its
     * dialogue actually starts (the first question is asked) — distinguishes a not-yet-started draft
     * from an unfinished chat so the AI-assistant widget can highlight the latter differently. A no-op
     * once already {@code IN_PROGRESS} (every later turn calls this again).
     */
    @Transactional
    public void markInProgress(Long entryId) {
        repository.findById(entryId).ifPresent(entry -> {
            if (!isUnstarted(entry.getStatus())) return;
            entry.setStatus(KnowledgeBankStatus.IN_PROGRESS.name());
            repository.save(entry);
        });
    }

    private boolean isUnstarted(String status) {
        return KnowledgeBankStatus.DRAFT.name().equals(status) || KnowledgeBankStatus.GAP.name().equals(status);
    }

    /**
     * The Android AI Assistant tab's quiz queue: {@code LEARNT} entries — a training lecture was
     * completed for the skill gap, now awaiting the on-device reinforcement quiz. Deliberately kept
     * separate from {@link #findDraftQueue()} (which the webapp's own widget also reads) rather than
     * folded in, since the webapp has no quiz UI and {@code KnowledgeBankDialogueController#isResumable}
     * doesn't accept {@code LEARNT} — mixing it into the shared queue would render a chip there that
     * 409s on tap.
     */
    @Transactional(readOnly = true)
    public List<KnowledgeBankEntry> findLearntQueue() {
        return repository.findByStatusInOrderByCreatedAtAsc(List.of(KnowledgeBankStatus.LEARNT.name()));
    }

    /**
     * Inserts a new {@code DRAFT} row — the general primitive for queueing a fact for the AI-assistant
     * dialogue, shared by the CV-match interview widget and the CV-generation clarification chat.
     * Always a fresh insert, never upserted: re-interviewing an already-confirmed
     * (project, skill, jobId) must not clobber the existing fact while a fresh dialogue is worked
     * through, and multiple confirmed results are allowed to accumulate per (project, skill) over time
     * (one per vacancy/dialogue session). Callers that instead need edit-in-place semantics — the
     * {@code /profile} MANUAL form — use {@link #upsertDraft}.
     */
    @Transactional
    public KnowledgeBankEntry createDraft(String project, Long projectId, String skill, String description,
                                           String question, KnowledgeBankSource source, String jobId, String vacancyText) {
        LocalDateTime now = LocalDateTime.now();
        KnowledgeBankEntry entry = new KnowledgeBankEntry(project, skill, description, question, source.name(), jobId, now, now);
        entry.setProjectId(projectId);
        entry.setVacancyText(vacancyText);
        entry.setStatus(KnowledgeBankStatus.DRAFT.name());
        return repository.save(entry);
    }

    /**
     * The {@code /profile} MANUAL form's write: upsert-by-{@code (project, skill, jobId=null)}
     * (case-insensitive on project/skill) exactly like {@link #upsert}, but always leaving the row
     * {@link KnowledgeBankStatus#DRAFT} (or {@link KnowledgeBankStatus#GAP} when {@code fromGap} is
     * true — the {@code /profile} "Skill Gap" tab's "Add skill" button, as opposed to this same
     * upsert's other callers) so a manually-typed note also goes through the AI-assistant dialogue
     * before becoming a usable fact. The upsert semantics are load-bearing for the form: editing an
     * existing (project, skill) and re-saving must overwrite in place rather than pile up duplicates.
     *
     * <p>Any previous {@link KnowledgeBankEntry#getAiAssistantResult()} and
     * {@link KnowledgeBankEntry#getDialogueTranscript()} are cleared — the freshly-edited raw text is a
     * new preliminary diagnosis, so the old dialogue's questions and synthesis no longer apply to it.
     */
    @Transactional
    public KnowledgeBankEntry upsertDraft(String project, String skill, String description,
                                           String question, KnowledgeBankSource source, boolean fromGap) {
        LocalDateTime now = LocalDateTime.now();
        KnowledgeBankEntry entry = repository.findByProjectIgnoreCaseAndSkillIgnoreCaseAndJobId(project, skill, null)
                .orElseGet(() -> new KnowledgeBankEntry(project, skill, description, question, source.name(), null, now, now));
        entry.setDescription(description);
        entry.setQuestion(question);
        entry.setSource(source.name());
        entry.setStatus((fromGap ? KnowledgeBankStatus.GAP : KnowledgeBankStatus.DRAFT).name());
        entry.setAiAssistantResult(null);
        entry.setDialogueTranscript(null);
        entry.setUpdatedAt(now);
        return repository.save(entry);
    }

    /**
     * Appends one turn to {@link KnowledgeBankEntry#getDialogueTranscript()}'s JSON array — needed
     * because the LLM engine is stateless per call, so each dialogue turn resends the full transcript
     * built from this column rather than continuing a session.
     */
    @Transactional
    public KnowledgeBankEntry appendTranscriptTurn(Long entryId, String role, String text, boolean skipped) {
        KnowledgeBankEntry entry = repository.findById(entryId)
                .orElseThrow(() -> new IllegalStateException("No knowledge bank entry " + entryId));
        ArrayNode transcript = readTranscript(entry.getDialogueTranscript());
        ObjectNode turn = objectMapper.createObjectNode();
        turn.put("role", role);
        turn.put("text", text);
        turn.put("skipped", skipped);
        transcript.add(turn);
        entry.setDialogueTranscript(transcript.toString());
        entry.setUpdatedAt(LocalDateTime.now());
        return repository.save(entry);
    }

    private ArrayNode readTranscript(String json) {
        if (json == null || json.isBlank()) return objectMapper.createArrayNode();
        try {
            JsonNode node = objectMapper.readTree(json);
            return node.isArray() ? (ArrayNode) node : objectMapper.createArrayNode();
        } catch (Exception e) {
            return objectMapper.createArrayNode();
        }
    }

    /**
     * Finalizes a dialogue once the candidate explicitly confirms the proposed summary — sets
     * {@link KnowledgeBankEntry#getAiAssistantResult()} and flips {@link KnowledgeBankEntry#getStatus()}
     * to {@link KnowledgeBankStatus#CONFIRMED}, making the entry eligible for {@link #findAllConfirmed()}.
     */
    @Transactional
    public KnowledgeBankEntry finalizeDialogue(Long entryId, String aiAssistantResult) {
        KnowledgeBankEntry entry = repository.findById(entryId)
                .orElseThrow(() -> new IllegalStateException("No knowledge bank entry " + entryId));
        entry.setAiAssistantResult(aiAssistantResult);
        entry.setStatus(KnowledgeBankStatus.CONFIRMED.name());
        entry.setUpdatedAt(LocalDateTime.now());
        return repository.save(entry);
    }

    /**
     * Terminal "decline this interview" action from the AI-assistant widget — the candidate chose not
     * to answer at all for this (project, skill), as opposed to {@link #finalizeDialogue}'s explicit
     * confirm. Sets {@link KnowledgeBankEntry#getStatus()} to {@link KnowledgeBankStatus#SKIPPED}, which removes it
     * from both {@link #findDraftQueue()} (status no longer DRAFT) and {@link #findAllConfirmed()}
     * (status isn't CONFIRMED or null) — it simply never becomes a usable fact. Reversible only by
     * deleting the row and re-creating a fresh draft (there is no un-skip).
     */
    @Transactional
    public KnowledgeBankEntry skip(Long entryId) {
        KnowledgeBankEntry entry = repository.findById(entryId)
                .orElseThrow(() -> new IllegalStateException("No knowledge bank entry " + entryId));
        entry.setStatus(KnowledgeBankStatus.SKIPPED.name());
        entry.setUpdatedAt(LocalDateTime.now());
        return repository.save(entry);
    }

    /**
     * Applies the terminal outcome of a dialogue run entirely on Android (see
     * {@code KnowledgeBankResolutionDto}) — same two shapes as {@link #finalizeDialogue}/{@link #skip}
     * (plus the {@code GAP}→{@code LEARNT} "training completed" transition, which carries no
     * {@code aiAssistantResult}), except the transcript is supplied wholesale (built turn-by-turn on
     * the phone, not via {@link #appendTranscriptTurn}) so the webapp's copy reflects the phone-run
     * conversation. A stale entry (already resolved, e.g. by the desktop, before this sync request
     * landed) is left untouched rather than overwritten, mirroring
     * {@code JobPostingRepository.confirmAndroidSynced}'s stale-ack tolerance.
     */
    @Transactional
    public void applyAndroidResolution(Long entryId, String status, String aiAssistantResult, String dialogueTranscript) {
        repository.findById(entryId).ifPresent(entry -> {
            boolean unresolved = isUnstarted(entry.getStatus())
                    || KnowledgeBankStatus.IN_PROGRESS.name().equals(entry.getStatus())
                    || KnowledgeBankStatus.LEARNT.name().equals(entry.getStatus());
            if (!unresolved) return;
            entry.setDialogueTranscript(dialogueTranscript);
            entry.setStatus(status);
            if (KnowledgeBankStatus.CONFIRMED.name().equals(status)) {
                entry.setAiAssistantResult(aiAssistantResult);
            }
            entry.setUpdatedAt(LocalDateTime.now());
            repository.save(entry);
        });
    }

    /**
     * Best-effort guess at which project the candidate would most likely be talking about when asked
     * about {@code skill} — the entry whose own skill+description shares the most significant words
     * with it (see {@link com.jobsearcher.service.TextOverlap}). Purely a UX convenience: it prefills
     * the "Project" field of the CV-match interview widget, and an empty result just leaves that
     * field blank. It never gates anything, so a wrong guess costs the candidate one edit.
     *
     * <p>Scans the whole bank in memory rather than pushing the scoring into SQL — the bank is one
     * candidate's own facts (tens of rows, not thousands), the same tradeoff
     * {@code CvMatchService.groundedOnly} already makes.
     */
    @Transactional(readOnly = true)
    public Optional<String> suggestProjectForSkill(String skill) {
        if (skill == null || skill.isBlank()) return Optional.empty();
        KnowledgeBankEntry best = null;
        int bestScore = 0;
        for (KnowledgeBankEntry entry : findAll()) {
            int score = TextOverlap.overlapCount(skill, entry.getSkill() + " " + entry.getDescription());
            if (score > bestScore) {
                bestScore = score;
                best = entry;
            }
        }
        return best == null ? Optional.empty() : Optional.ofNullable(best.getProject());
    }

    @Transactional
    public void delete(Long id) {
        repository.deleteById(id);
    }

    /**
     * Renames the skill on a single entry — backs the {@code /profile} Knowledge Bank table's
     * clickable skill pill. Unlike {@link #combine}, this never touches {@link #status}: it's a plain
     * label edit on whichever row was clicked, not a lifecycle transition. The caller
     * ({@code KnowledgeBankController#renameSkill}) is responsible for sweeping the Master CV text for
     * leftover mentions of the old name, since that's a cross-cutting concern this manager doesn't own.
     */
    @Transactional
    public KnowledgeBankEntry renameSkill(Long id, String newSkill) {
        KnowledgeBankEntry entry = repository.findById(id)
                .orElseThrow(() -> new IllegalStateException("No knowledge bank entry " + id));
        entry.setSkill(newSkill);
        entry.setUpdatedAt(LocalDateTime.now());
        return repository.save(entry);
    }

    /**
     * The {@code /profile} "Combine" bulk action: files {@code combinedDescription} (an LLM synthesis
     * of {@code sources}' descriptions supplied by {@code KnowledgeBankCombineService}) as a new
     * {@code CONFIRMED}/{@link KnowledgeBankSource#COMBINED} row under {@code resultSkill} (the name the
     * candidate typed in the combine dialog — sources are no longer required to share one skill), then
     * flips every row in {@code sources} to {@link KnowledgeBankStatus#DEPRECATED} so they drop out of
     * {@link #findAllConfirmed()} — but stay in the table (not deleted), so a mistaken combine can be
     * undone one row at a time via {@link #revert}. {@code project} is kept as-is when every source
     * agrees, otherwise the distinct project labels are joined so the merged row's provenance stays
     * visible.
     */
    @Transactional
    public KnowledgeBankEntry combine(List<KnowledgeBankEntry> sources, String combinedDescription, String resultSkill) {
        LocalDateTime now = LocalDateTime.now();
        String skill = resultSkill;
        String project = sources.stream()
                .map(KnowledgeBankEntry::getProject)
                .filter(p -> p != null && !p.isBlank())
                .distinct()
                .collect(java.util.stream.Collectors.joining(" + "));
        KnowledgeBankEntry combined = new KnowledgeBankEntry(project, skill, combinedDescription, null,
                KnowledgeBankSource.COMBINED.name(), null, now, now);
        combined.setStatus(KnowledgeBankStatus.CONFIRMED.name());
        combined.setAiAssistantResult(combinedDescription);
        combined = repository.save(combined);
        for (KnowledgeBankEntry source : sources) {
            source.setStatus(KnowledgeBankStatus.DEPRECATED.name());
            source.setUpdatedAt(now);
            repository.save(source);
        }
        return combined;
    }

    /**
     * Undoes a mistaken {@link #combine}: flips one {@link KnowledgeBankStatus#DEPRECATED} row back to
     * {@code CONFIRMED}, restoring it to {@link #findAllConfirmed()}. Leaves the {@code COMBINED} row
     * it was merged into untouched — the two simply coexist afterward, same as the app already
     * tolerates multiple confirmed rows accumulating per (project, skill) over time.
     */
    @Transactional
    public KnowledgeBankEntry revert(Long id) {
        KnowledgeBankEntry entry = repository.findById(id)
                .orElseThrow(() -> new IllegalStateException("No knowledge bank entry " + id));
        entry.setStatus(KnowledgeBankStatus.CONFIRMED.name());
        entry.setUpdatedAt(LocalDateTime.now());
        return repository.save(entry);
    }
}

package com.jobsearcher.model;

/**
 * Lifecycle of a {@link KnowledgeBankEntry} — see {@link KnowledgeBankEntry#getStatus()}. The column
 * itself stays a plain nullable {@code String} ({@code null} = legacy/confirmed), so this enum is used
 * via {@link #name()} at the persistence boundary rather than as a {@code @Enumerated} field.
 */
public enum KnowledgeBankStatus {
    /** Awaiting a {@code KnowledgeBankDialogueService} dialogue — no question asked yet. */
    DRAFT,
    /**
     * Same "awaiting dialogue" meaning as {@code DRAFT} (queued/resumable identically, including in
     * {@code KnowledgeBankManager#findDraftQueue}), but marks a row specifically captured from the
     * {@code /profile} "Skill Gap" tab's "Add skill" button ({@code KnowledgeBankController#upsert}
     * with {@code fromGap=true}) — so that origin stays visible even though the row is stored via the
     * same {@code source=MANUAL} upsert as the tab's non-gap siblings.
     */
    GAP,
    /** The dialogue has started (at least one question asked) but not yet confirmed or skipped — an unfinished chat, resumable from {@link com.jobsearcher.model.KnowledgeBankEntry#getDialogueTranscript()}. Otherwise gated identically to {@code DRAFT} (same queue, same turn/skip endpoints). */
    IN_PROGRESS,
    /**
     * A {@code GAP} entry the candidate has finished a training lecture for, on Android (see
     * {@code AiAssistantFragment#showTrainingDialog}) — the phone sets this via the same
     * {@code applyAndroidResolution} path as a resolved dialogue, once the candidate taps "mark as
     * learnt" after the Gemini/Claude hand-off. Surfaced by {@code KnowledgeBankManager#findLearntQueue}
     * as a separate, quiz-mode queue (not mixed into {@code findDraftQueue}, since a webapp browser
     * tapping it would otherwise 409 against {@code KnowledgeBankDialogueController#isResumable}) — the
     * candidate re-selects the skill to answer reinforcement questions (the {@code kb_quiz_prompt}
     * dialogue, on-device only), which finalizes into {@code CONFIRMED} exactly like a normal interview.
     */
    LEARNT,
    /** A finalized fact — same meaning as {@code status IS NULL} (legacy rows), just explicit for new ones. */
    CONFIRMED,
    /** Candidate explicitly declined the interview; terminal, excluded from both the draft queue and the confirmed bank. */
    SKIPPED,
    /** Superseded by a {@code COMBINED} row (see {@code KnowledgeBankManager#combine}); excluded from the confirmed bank but kept, not deleted, so {@code KnowledgeBankManager#revert} can restore it. */
    DEPRECATED
}

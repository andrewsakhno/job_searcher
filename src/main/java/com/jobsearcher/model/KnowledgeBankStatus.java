package com.jobsearcher.model;

/**
 * Lifecycle of a {@link KnowledgeBankEntry} — see {@link KnowledgeBankEntry#getStatus()}. The column
 * itself stays a plain nullable {@code String} ({@code null} = legacy/confirmed), so this enum is used
 * via {@link #name()} at the persistence boundary rather than as a {@code @Enumerated} field.
 */
public enum KnowledgeBankStatus {
    /** Awaiting a {@code KnowledgeBankDialogueService} dialogue. */
    DRAFT,
    /** A finalized fact — same meaning as {@code status IS NULL} (legacy rows), just explicit for new ones. */
    CONFIRMED,
    /** Candidate explicitly declined the interview; terminal, excluded from both the draft queue and the confirmed bank. */
    SKIPPED,
    /** Superseded by a {@code COMBINED} row (see {@code KnowledgeBankManager#combine}); excluded from the confirmed bank but kept, not deleted, so {@code KnowledgeBankManager#revert} can restore it. */
    DEPRECATED
}

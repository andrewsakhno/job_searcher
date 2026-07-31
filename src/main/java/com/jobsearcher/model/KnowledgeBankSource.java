package com.jobsearcher.model;

/** How a {@link KnowledgeBankEntry} was captured — see {@link KnowledgeBankEntry#getSource()}. */
public enum KnowledgeBankSource {
    /** Typed by hand on the {@code /profile} Knowledge Bank card. */
    MANUAL,
    /** Answered during a CV-generation clarification chat or the CV-match interview widget. */
    DIALOGUE,
    /** LLM-merged synthesis of 2+ same-skill rows via the {@code /profile} "Combine" bulk action (see {@code KnowledgeBankManager#combine}). */
    COMBINED
}

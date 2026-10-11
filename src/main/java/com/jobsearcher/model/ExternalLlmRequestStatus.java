package com.jobsearcher.model;

/** Lifecycle of an {@link ExternalLlmRequest}. */
public enum ExternalLlmRequestStatus {
    /** Waiting for an external model to claim it (also the state after a release or a follow-up step). */
    PENDING,
    /** Handed to an external model by {@code llm_queue_next}; awaiting its {@code llm_queue_submit}. */
    CLAIMED,
    /** A submitted result is currently being replayed through the original handler. */
    APPLYING,
    /** Result applied successfully. */
    DONE,
    /** The model (or the handler) needs human input; the result column carries the clarifications. */
    NEEDS_INPUT,
    /** The external model reported it cannot complete the request; nothing was applied. */
    REJECTED,
    /** Applying the result failed (e.g. unparseable payload); see the error message. */
    ERROR,
    /** Cancelled by an operator. */
    CANCELLED
}

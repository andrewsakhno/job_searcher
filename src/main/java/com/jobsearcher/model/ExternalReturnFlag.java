package com.jobsearcher.model;

/** The {@code flag} an external model returns in its JSON envelope. */
public enum ExternalReturnFlag {
    /** {@code data} holds the answer the original prompt asked for. */
    DONE,
    /** The model needs candidate input; {@code clarifications} holds the questions. */
    NEEDS_INPUT,
    /** The model cannot answer; {@code message} says why. */
    CANNOT_COMPLETE,
    /** The model failed; {@code message} says why. */
    ERROR
}

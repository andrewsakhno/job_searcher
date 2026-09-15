package com.jobsearcher.model;

/** Lifecycle of an {@link ApplyFlowCommand} — mirrors {@link ChatControlCommandStatus}, kept as its own type since it belongs to a different command table/feature. */
public enum ApplyFlowCommandStatus {
    /** Persisted, broadcast over SSE, not yet picked up by the side panel. */
    PENDING,
    /** The side panel atomically claimed it (see {@code ApplyFlowBridgeService#claim}) — executing now. */
    CLAIMED,
    /** The extension executed it and reported success. */
    DONE,
    /** The extension executed it and reported failure, or it was never claimed and timed out. */
    ERROR
}

package com.jobsearcher.model;

/** Lifecycle of a {@link ChatControlCommand} — see that class's javadoc for the full flow. */
public enum ChatControlCommandStatus {
    /** Persisted, broadcast over SSE, not yet picked up by any side panel. */
    PENDING,
    /** A side panel atomically claimed it (see {@code ChatControlBridgeService#claim}) — executing now. Guards against two open side panels (one per window) both acting on the same push. */
    CLAIMED,
    /** The extension executed it and reported success. */
    DONE,
    /** The extension executed it and reported failure, or it was never claimed and timed out. */
    ERROR
}

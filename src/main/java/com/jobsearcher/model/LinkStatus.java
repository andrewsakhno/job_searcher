package com.jobsearcher.model;

/** Outcome of {@code LinkCheckerService}'s periodic liveness check against {@link JobPosting#getUrl()}. */
public enum LinkStatus {
    /** Never checked yet, or the last check couldn't tell (network error, bot-block, ambiguous response). */
    UNKNOWN,
    ALIVE,
    /** Listing removed — 404/410, or the source redirected the link back to its own homepage/root. */
    GONE,
    /** Page still resolves but says the position itself was closed/filled. */
    CLOSED,
    /** Page still resolves but says it isn't taking applications anymore. */
    NOT_ACCEPTING
}

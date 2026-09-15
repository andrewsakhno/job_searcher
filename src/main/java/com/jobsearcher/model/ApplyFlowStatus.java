package com.jobsearcher.model;

/** Lifecycle of an {@link ApplyFlow} — see that class's javadoc. */
public enum ApplyFlowStatus {
    /** Replays cleanly (or has never failed a replay yet) — safe for the batch runner to use with no external model involved. */
    ACTIVE,
    /** A replay halted on {@code brokenStepIndex} — the site changed under this step, or it was recorded wrong. Needs a repair recording session before the batch runner will use it again. */
    BROKEN,
    /** An external model tried to auto-apply on this platform and gave up — either no flow was ever recorded for it, or the existing one can't be salvaged by a repair. Needs a human to record it from scratch via the vacancies page's "Record" button; never set by the replay engine itself. */
    NO_FLOW
}

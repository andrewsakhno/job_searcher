package com.jobsearcher.sync;

/** Record kinds on the outbox/inbox wire. */
public final class SyncKind {
    public static final String FULL = "FULL";
    public static final String PARTIAL = "PARTIAL";
    public static final String DELETE = "DELETE";

    private SyncKind() {}
}

package com.jobsearcher.android.sync;

import com.jobsearcher.android.prefs.SyncPreferences;

/**
 * The webapp's wall clock as best the device knows it. Outbox records are stamped with this so the
 * two sides compare timestamps from one timeline; the offset is re-learned from every exchange
 * response (server time minus device time) and persisted so a restart doesn't fall back to the raw
 * device clock before the first exchange.
 */
public final class SyncClock {

    private static volatile long offsetMs;

    private SyncClock() {}

    public static void init(SyncPreferences prefs) {
        offsetMs = prefs.getClockOffsetMs();
    }

    public static void update(SyncPreferences prefs, long serverTimeMs, long requestStartedMs) {
        // The server stamped its time somewhere inside the round trip; assume the middle.
        long deviceNow = System.currentTimeMillis();
        long deviceMid = requestStartedMs + (deviceNow - requestStartedMs) / 2;
        offsetMs = serverTimeMs - deviceMid;
        prefs.setClockOffsetMs(offsetMs);
    }

    public static long now() {
        return System.currentTimeMillis() + offsetMs;
    }
}

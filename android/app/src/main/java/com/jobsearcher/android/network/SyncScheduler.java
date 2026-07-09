package com.jobsearcher.android.network;

import android.content.Context;

import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;

import java.util.concurrent.TimeUnit;

/**
 * Drives the background sync loop via a self-rescheduling one-time {@link SyncWorker}.
 *
 * <p>Adaptive cadence (see {@link #delayForStreak}):
 * <ul>
 *   <li>reachable, or tick skipped because not on WiFi → next tick in {@value #BASE_MINUTES} min</li>
 *   <li>1st–2nd consecutive failure (WiFi up, webapp down) → {@value #RETRY_MINUTES} min</li>
 *   <li>3rd+ consecutive failure → {@value #BACKOFF_MINUTES} min (hourly until reachable)</li>
 * </ul>
 */
public final class SyncScheduler {

    public static final String WORK_NAME = "periodic-sync";

    public static final long BASE_MINUTES    = 15; // reachable, or skipped (no WiFi)
    public static final long RETRY_MINUTES   = 30; // 1st–2nd consecutive failures
    public static final long BACKOFF_MINUTES = 60; // 3rd+ consecutive failures

    private SyncScheduler() {}

    /** Kick off the loop if nothing is pending yet (call on app start). */
    public static void ensureScheduled(Context ctx) {
        enqueue(ctx, BASE_MINUTES, ExistingWorkPolicy.KEEP);
    }

    /** Schedule the next tick, replacing any pending one (but not a currently-running one). */
    public static void scheduleNext(Context ctx, long delayMinutes) {
        enqueue(ctx, delayMinutes, ExistingWorkPolicy.APPEND_OR_REPLACE);
    }

    /** Map the (already updated) consecutive-failure streak to the next delay. */
    public static long delayForStreak(int failureStreak) {
        if (failureStreak <= 0) return BASE_MINUTES;
        if (failureStreak <= 2) return RETRY_MINUTES;
        return BACKOFF_MINUTES;
    }

    private static void enqueue(Context ctx, long delayMinutes, ExistingWorkPolicy policy) {
        OneTimeWorkRequest req = new OneTimeWorkRequest.Builder(SyncWorker.class)
            .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
            .build();
        WorkManager.getInstance(ctx).enqueueUniqueWork(WORK_NAME, policy, req);
    }
}

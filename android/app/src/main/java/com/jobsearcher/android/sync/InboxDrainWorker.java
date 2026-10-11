package com.jobsearcher.android.sync;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

/**
 * Keep-alive for {@link InboxProcessor}: the drain itself runs on its own static thread, but while the
 * app is in the background the process can be frozen or killed mid-drain. Holding a WorkManager job
 * for the duration keeps the process eligible to run; if the process dies anyway, WorkManager
 * restarts this worker, which restarts the drain (the inbox is persisted and applied transactionally).
 */
public class InboxDrainWorker extends Worker {

    private static final String WORK_NAME = "inbox-drain";
    private static final long POLL_MS = 500;
    private static final long MAX_WAIT_MS = 8 * 60 * 1000L;

    public InboxDrainWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    /** Enqueues the keep-alive unless one is already pending/running. */
    public static void ensureScheduled(Context context) {
        WorkManager.getInstance(context.getApplicationContext()).enqueueUniqueWork(
            WORK_NAME, ExistingWorkPolicy.KEEP, new OneTimeWorkRequest.Builder(InboxDrainWorker.class).build());
    }

    @NonNull
    @Override
    public Result doWork() {
        Context app = getApplicationContext();
        long deadline = System.currentTimeMillis() + MAX_WAIT_MS;
        InboxProcessor.requestDrain(app, null);
        try {
            while (!isStopped() && System.currentTimeMillis() < deadline) {
                if (InboxProcessor.isIdle(app)) return Result.success();
                Thread.sleep(POLL_MS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.retry();
        }
        // Stopped by the system or still draining at the deadline: run again.
        return InboxProcessor.isIdle(app) ? Result.success() : Result.retry();
    }
}

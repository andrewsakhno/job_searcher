package com.jobsearcher.android.network;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.work.Data;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.util.HashMap;
import java.util.Map;

import retrofit2.Response;

/**
 * Runs one LinkedIn Notifications tab action (send/cancel/answer) as durable WorkManager work,
 * owned by WorkManager rather than by {@code LinkedinNotificationsFragment}'s own executor — so
 * switching tabs (which tears that executor down in {@code onDestroyView}) or the app going to the
 * background can never cut the HTTP call short. Retries on WorkManager's own backoff if the webapp
 * isn't reachable yet, same as the periodic {@link SyncWorker} tick.
 */
public class LinkedinDraftActionWorker extends Worker {

    private static final String TAG = "LinkedinDraftActionWorker";
    private static final int MAX_ATTEMPTS = 4;

    public static final String KEY_ACTION = "action";
    public static final String KEY_DRAFT_ID = "draftId";
    public static final String KEY_TEXT = "text";

    public static final String ACTION_SEND = "send";
    public static final String ACTION_CANCEL = "cancel";
    public static final String ACTION_ANSWER = "answer";

    /** Same cadence the fragment used to drive itself with via postDelayed — long enough to cover
     *  the extension's ~3s fast poll plus the browser actually clicking Send, now just run as
     *  sequential sleeps inside the one durable unit of work instead. */
    private static final long[] FOLLOWUP_SYNC_DELAYS_MS = {4000, 4000, 7000};

    public LinkedinDraftActionWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    public static String uniqueWorkName(long draftId) {
        return "linkedin-action-" + draftId;
    }

    public static Data inputFor(String action, long draftId, String text) {
        Data.Builder builder = new Data.Builder()
            .putString(KEY_ACTION, action)
            .putLong(KEY_DRAFT_ID, draftId);
        if (text != null) builder.putString(KEY_TEXT, text);
        return builder.build();
    }

    @NonNull
    @Override
    public Result doWork() {
        String action = getInputData().getString(KEY_ACTION);
        long draftId = getInputData().getLong(KEY_DRAFT_ID, -1);
        String text = getInputData().getString(KEY_TEXT);
        if (action == null || draftId < 0) return Result.failure();

        SyncManager syncManager = new SyncManager(getApplicationContext());
        String host = syncManager.resolveHost();
        if (host == null) {
            return getRunAttemptCount() >= MAX_ATTEMPTS ? Result.failure() : Result.retry();
        }

        try {
            SyncApiService api = syncManager.apiFor(host);
            Response<Map<String, Object>> response;
            switch (action) {
                case ACTION_SEND: {
                    Map<String, String> body = new HashMap<>();
                    if (text != null) body.put("text", text);
                    response = api.approveLinkedinDraftSend(draftId, body).execute();
                    break;
                }
                case ACTION_CANCEL: {
                    Map<String, Boolean> body = new HashMap<>();
                    body.put("cancelled", true);
                    response = api.cancelLinkedinDraft(draftId, body).execute();
                    break;
                }
                case ACTION_ANSWER: {
                    Map<String, String> body = new HashMap<>();
                    body.put("answer", text);
                    response = api.answerLinkedinPendingQuestion(draftId, body).execute();
                    break;
                }
                default:
                    return Result.failure();
            }
            if (!response.isSuccessful()) {
                Log.w(TAG, action + " failed for draft " + draftId + ": HTTP " + response.code());
                return getRunAttemptCount() >= MAX_ATTEMPTS ? Result.failure() : Result.retry();
            }
        } catch (Exception e) {
            Log.e(TAG, action + " failed for draft " + draftId, e);
            return getRunAttemptCount() >= MAX_ATTEMPTS ? Result.failure() : Result.retry();
        }

        // Best-effort follow-up syncs so the row degrades to its resolved shape near-real-time
        // instead of waiting for the next periodic background sync — this loop is what used to be
        // the fragment's scheduleFollowUpSyncs(), just no longer tied to the fragment's lifecycle.
        for (long delay : FOLLOWUP_SYNC_DELAYS_MS) {
            try {
                Thread.sleep(delay);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Result.success();
            }
            syncManager.syncNow();
        }
        return Result.success();
    }
}

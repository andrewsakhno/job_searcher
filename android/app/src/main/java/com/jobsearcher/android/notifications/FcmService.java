package com.jobsearcher.android.notifications;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;

import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationCompat;

import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;
import com.jobsearcher.android.MainActivity;
import com.jobsearcher.android.R;
import com.jobsearcher.android.db.AppDatabase;
import com.jobsearcher.android.db.entity.LinkedinNotificationEntity;
import com.jobsearcher.android.network.SyncManager;
import com.jobsearcher.android.prefs.SyncPreferences;
import com.jobsearcher.android.util.LocaleHelper;

import java.util.Map;

/**
 * Receives the FCM push {@code PushNotificationService} sends the moment a LinkedIn reply draft is
 * ready — see the {@code job-searcher} backend module's {@code com.jobsearcher.service.PushNotificationService}
 * (not on this Android module's classpath). Registered in AndroidManifest.xml against
 * {@code com.google.firebase.MESSAGING_EVENT}.
 */
public class FcmService extends FirebaseMessagingService {

    private static final String TAG = "FcmService";
    private static final String CHANNEL_ID = "linkedin_ready_draft";
    private static final String DATA_TYPE_LINKEDIN_READY_DRAFT = "linkedin_ready_draft";
    /** {@code PushNotificationService#notifyLinkedinQuestionPending} — same tap target (the draft/question id opens the same LinkedIn Notifications tab row, just rendered in its question shape), only the title/body copy differs, already carried in the FCM notification payload itself. */
    private static final String DATA_TYPE_LINKEDIN_PENDING_QUESTION = "linkedin_pending_question";

    /** MainActivity intent extra: presence alone is the signal to switch to the LinkedIn Notifications tab; the value is the draft id to open, or -1 if the push carried none. */
    public static final String EXTRA_OPEN_LINKEDIN_DRAFT_ID = "open_linkedin_draft_id";

    /**
     * Dismisses a previously-posted {@link #showNotification} for this draft id — called from
     * {@code SyncManager#applyLinkedinNotifications} once a draft resolves (sent, whether via the
     * app's approve-send flow or the extension auto-sending it directly) or drops out of the
     * backend's mirror, so a resolved draft's system-tray notification doesn't linger forever
     * alongside whatever still genuinely needs the candidate's attention.
     */
    public static void cancelNotification(Context context, long draftId) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager != null) manager.cancel((int) draftId);
    }

    @Override
    public void onNewToken(String token) {
        super.onNewToken(token);
        // Saved instantly, no network needed — actually pushing it to the webapp rides the next
        // successful sync round-trip (SyncManager#registerFcmTokenIfNeeded), which already knows a
        // reachable host; kick one off now so a fresh install doesn't wait for the periodic scheduler.
        new SyncPreferences(getApplicationContext()).setFcmToken(token);
        new Thread(() -> new SyncManager(getApplicationContext()).syncNow()).start();
    }

    @Override
    public void onMessageReceived(RemoteMessage message) {
        super.onMessageReceived(message);
        Map<String, String> data = message.getData();
        String type = data.get("type");
        if (!DATA_TYPE_LINKEDIN_READY_DRAFT.equals(type) && !DATA_TYPE_LINKEDIN_PENDING_QUESTION.equals(type)) {
            return;
        }
        long draftId = parseDraftId(data.get("draftId"));
        RemoteMessage.Notification notification = message.getNotification();
        Context localized = LocaleHelper.wrap(getApplicationContext(), new SyncPreferences(this).getAppLanguage());
        String title = notification != null && notification.getTitle() != null
                ? notification.getTitle() : localized.getString(R.string.app_name);
        String body = notification != null ? notification.getBody() : null;

        // The FCM-side TTL/collapse key (see PushNotificationService) cuts down on stale bursts after
        // a long offline stretch, but a push can still land for a draft the local mirror already knows
        // is resolved (sent/cancelled/answered elsewhere while this phone was briefly unreachable) — Room
        // queries can't run on this callback's thread, so the local check + the actual post both move
        // to a background thread (mirrors onNewToken's pattern above).
        boolean isQuestion = DATA_TYPE_LINKEDIN_PENDING_QUESTION.equals(type);
        new Thread(() -> {
            if (draftId >= 0 && isAlreadyResolved(draftId, isQuestion)) {
                Log.d(TAG, "Dropping stale push for already-resolved draft " + draftId);
                return;
            }
            showNotification(title, body, draftId);
        }).start();
    }

    private boolean isAlreadyResolved(long draftId, boolean isQuestion) {
        LinkedinNotificationEntity local = AppDatabase.get(getApplicationContext())
                .linkedinNotificationDao().findById(draftId);
        if (local == null) return false;
        if (local.sent || local.cancelled) return true;
        return isQuestion && !local.needsAnswer;
    }

    private long parseDraftId(String raw) {
        try {
            return raw == null ? -1L : Long.parseLong(raw);
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private void showNotification(String title, String body, long draftId) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager == null) return;
        ensureChannel(manager);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ActivityCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            return;
        }

        Intent intent = new Intent(this, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra(EXTRA_OPEN_LINKEDIN_DRAFT_ID, draftId);
        PendingIntent pendingIntent = PendingIntent.getActivity(
                this, (int) draftId, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent);

        manager.notify((int) draftId, builder.build());
        Log.d(TAG, "Posted LinkedIn ready-draft notification for id " + draftId);
    }

    private void ensureChannel(NotificationManager manager) {
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, getString(R.string.notification_channel_linkedin_name), NotificationManager.IMPORTANCE_HIGH);
        channel.setDescription(getString(R.string.notification_channel_linkedin_description));
        manager.createNotificationChannel(channel);
    }
}

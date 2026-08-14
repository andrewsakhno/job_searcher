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

    /** MainActivity intent extra: presence alone is the signal to switch to the Notification tab; the value is the draft id to open, or -1 if the push carried none. */
    public static final String EXTRA_OPEN_LINKEDIN_DRAFT_ID = "open_linkedin_draft_id";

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
        if (!DATA_TYPE_LINKEDIN_READY_DRAFT.equals(data.get("type"))) {
            return;
        }
        long draftId = parseDraftId(data.get("draftId"));
        RemoteMessage.Notification notification = message.getNotification();
        Context localized = LocaleHelper.wrap(getApplicationContext(), new SyncPreferences(this).getAppLanguage());
        String title = notification != null && notification.getTitle() != null
                ? notification.getTitle() : localized.getString(R.string.app_name);
        String body = notification != null ? notification.getBody() : null;
        showNotification(title, body, draftId);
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

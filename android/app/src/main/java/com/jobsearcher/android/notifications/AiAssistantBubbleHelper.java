package com.jobsearcher.android.notifications;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.widget.Toast;

import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationCompat;
import androidx.core.app.Person;
import androidx.core.content.pm.ShortcutInfoCompat;
import androidx.core.content.pm.ShortcutManagerCompat;
import androidx.core.graphics.drawable.IconCompat;

import com.jobsearcher.android.R;
import com.jobsearcher.android.prefs.SyncPreferences;
import com.jobsearcher.android.ui.aiassistant.AiAssistantBubbleActivity;
import com.jobsearcher.android.util.LocaleHelper;

/**
 * Posts the notification that lets the user "pop out" the AI Assistant as an Android 17 app
 * bubble ({@code AiAssistantBubbleActivity}). Bubbles need the notification tied to a dynamic,
 * long-lived conversation shortcut (platform requirement since Android 11) — a plain
 * PendingIntent+icon {@code BubbleMetadata} is deprecated and unreliable on newer OEM launchers.
 */
public final class AiAssistantBubbleHelper {

    private static final String CHANNEL_ID = "ai_assistant_bubble";
    private static final String SHORTCUT_ID = "ai_assistant_bubble";
    private static final int NOTIFICATION_ID = 2;

    private AiAssistantBubbleHelper() {}

    /** True once the device's API level can actually surface a shortcut-based bubble. */
    public static boolean isSupported() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R;
    }

    public static void showBubble(Context context) {
        if (!isSupported()) {
            Toast.makeText(context, R.string.ai_assistant_bubble_unsupported, Toast.LENGTH_SHORT).show();
            return;
        }

        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;

        // Wrapped fresh so the bubble label/message reflect the current app-language pref,
        // mirroring NotificationHelper#notifyNewVacancies.
        Context localized = LocaleHelper.wrap(context, new SyncPreferences(context).getAppLanguage());

        ensureChannel(manager, localized);

        if (ActivityCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(context, R.string.ai_assistant_bubble_unsupported, Toast.LENGTH_SHORT).show();
            return;
        }

        IconCompat icon = IconCompat.createWithResource(context, R.mipmap.ic_launcher);

        Person botPerson = new Person.Builder()
            .setName(localized.getString(R.string.ai_assistant_bubble_label))
            .setIcon(icon)
            .setBot(true)
            .build();

        Intent shortcutIntent = new Intent(context, AiAssistantBubbleActivity.class);
        shortcutIntent.setAction(Intent.ACTION_VIEW);

        ShortcutInfoCompat shortcut = new ShortcutInfoCompat.Builder(context, SHORTCUT_ID)
            .setLongLived(true)
            .setIntent(shortcutIntent)
            .setShortLabel(localized.getString(R.string.ai_assistant_bubble_label))
            .setIcon(icon)
            .setPerson(botPerson)
            .build();
        ShortcutManagerCompat.pushDynamicShortcut(context, shortcut);

        // Bubble intents are launched by the system on the app's behalf, which needs to be able
        // to fill in extras (e.g. windowing metadata) — hence MUTABLE rather than this app's
        // usual IMMUTABLE content intents (see NotificationHelper).
        PendingIntent bubbleIntent = PendingIntent.getActivity(
            context, 0, shortcutIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);

        NotificationCompat.BubbleMetadata bubbleMetadata = new NotificationCompat.BubbleMetadata.Builder(SHORTCUT_ID)
            .setDesiredHeight(dp(context, 640))
            .setAutoExpandBubble(true)
            .setSuppressNotification(true)
            .build();

        NotificationCompat.MessagingStyle style = new NotificationCompat.MessagingStyle(botPerson)
            .addMessage(localized.getString(R.string.ai_assistant_bubble_message), System.currentTimeMillis(), botPerson);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setStyle(style)
            .setShortcutId(SHORTCUT_ID)
            .setBubbleMetadata(bubbleMetadata)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .addPerson(botPerson)
            .setContentIntent(bubbleIntent)
            .setAutoCancel(true);

        manager.notify(NOTIFICATION_ID, builder.build());
    }

    private static void ensureChannel(NotificationManager manager, Context localized) {
        NotificationChannel channel = new NotificationChannel(
            CHANNEL_ID, localized.getString(R.string.ai_assistant_bubble_channel_name), NotificationManager.IMPORTANCE_HIGH);
        channel.setDescription(localized.getString(R.string.ai_assistant_bubble_channel_description));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            channel.setAllowBubbles(true);
        }
        manager.createNotificationChannel(channel);
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}

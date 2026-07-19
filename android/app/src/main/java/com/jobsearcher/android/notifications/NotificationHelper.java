package com.jobsearcher.android.notifications;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationCompat;

import com.jobsearcher.android.MainActivity;
import com.jobsearcher.android.R;
import com.jobsearcher.android.prefs.SyncPreferences;
import com.jobsearcher.android.util.LocaleHelper;

/**
 * Posts a system notification when a sync (foreground or background {@link
 * com.jobsearcher.android.network.SyncWorker} tick) finds new vacancies, so the user is alerted
 * even if the app is not in the foreground. Complements — does not replace — the in-app
 * "New vacancies found!" banner (see {@code VacanciesFragment.showNewVacanciesBanner}).
 */
public final class NotificationHelper {

    private static final String CHANNEL_ID = "new_vacancies";
    private static final int NOTIFICATION_ID = 1;

    private NotificationHelper() {}

    public static void notifyNewVacancies(Context context, int count) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;

        // Wrapped fresh (not cached) so the notification always reflects the current app-language
        // pref, even when posted from a background SyncWorker tick that never touched an Activity.
        Context localized = LocaleHelper.wrap(context, new SyncPreferences(context).getAppLanguage());

        ensureChannel(manager, localized);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ActivityCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            return;
        }

        Intent intent = new Intent(context, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pendingIntent = PendingIntent.getActivity(
            context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String text = count == 1
            ? localized.getString(R.string.notification_new_vacancy_singular)
            : localized.getString(R.string.notification_new_vacancies_plural, count);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(localized.getString(R.string.app_name))
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent);

        manager.notify(NOTIFICATION_ID, builder.build());
    }

    private static void ensureChannel(NotificationManager manager, Context localized) {
        NotificationChannel channel = new NotificationChannel(
            CHANNEL_ID, localized.getString(R.string.notification_channel_name), NotificationManager.IMPORTANCE_DEFAULT);
        channel.setDescription(localized.getString(R.string.notification_channel_description));
        manager.createNotificationChannel(channel);
    }
}

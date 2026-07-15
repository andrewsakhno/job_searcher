package com.jobsearcher.android.network;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.jobsearcher.android.prefs.SyncPreferences;

/**
 * One tick of the adaptive background sync loop. Each run reschedules the next tick itself
 * (see {@link SyncScheduler}), so the loop survives the app being backgrounded or restarted.
 *
 * <p>If the phone is not on WiFi (mobile data or offline) and no Tailscale fallback host is
 * configured ({@link SyncPreferences#getTailscaleHost()}), the tick is skipped without touching
 * the failure streak, and the next tick is scheduled at the base cadence. With a Tailscale host
 * configured, ticks proceed on mobile data too — the webapp may be reachable away from home.
 */
public class SyncWorker extends Worker {

    private static final String TAG = "SyncWorker";

    public SyncWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context ctx = getApplicationContext();
        SyncPreferences prefs = new SyncPreferences(ctx);

        if (!isOnWifi(ctx) && prefs.getTailscaleHost() == null) {
            Log.d(TAG, "Not on WiFi and no Tailscale host configured — skipping sync tick");
            SyncScheduler.scheduleNext(ctx, SyncScheduler.BASE_MINUTES);
            return Result.success();
        }

        boolean ok = new SyncManager(ctx).syncNow();
        int streak = ok ? 0 : prefs.getFailureStreak() + 1;
        prefs.setFailureStreak(streak);

        long next = SyncScheduler.delayForStreak(streak);
        Log.d(TAG, "Sync " + (ok ? "ok" : "failed") + "; streak=" + streak + "; next=" + next + "m");
        SyncScheduler.scheduleNext(ctx, next);
        return Result.success();
    }

    private static boolean isOnWifi(Context ctx) {
        ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return false;
        Network net = cm.getActiveNetwork();
        if (net == null) return false;
        NetworkCapabilities caps = cm.getNetworkCapabilities(net);
        return caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
    }
}

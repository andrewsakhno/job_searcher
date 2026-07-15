package com.jobsearcher.android.prefs;

import android.content.Context;
import android.content.SharedPreferences;

public class SyncPreferences {

    private static final String PREFS_NAME = "sync_prefs";
    private static final String KEY_LAST_SYNC_AT = "last_sync_at";
    private static final String KEY_WEBAPP_HOST = "webapp_host";
    private static final String KEY_TAILSCALE_HOST = "tailscale_host";
    private static final String KEY_FAILURE_STREAK = "failure_streak";
    private static final String KEY_CV_MATCH_THRESHOLD_GREEN = "cv_match_threshold_green";
    private static final String KEY_CV_MATCH_THRESHOLD_YELLOW_LOW = "cv_match_threshold_yellow_low";
    private static final String KEY_CV_MATCH_THRESHOLD_YELLOW_HIGH = "cv_match_threshold_yellow_high";
    private static final String KEY_HIDE_APPLIED_DELETED = "hide_applied_deleted";
    private static final int DEFAULT_THRESHOLD_GREEN = 80;
    private static final int DEFAULT_THRESHOLD_YELLOW_LOW = 40;
    private static final int DEFAULT_THRESHOLD_YELLOW_HIGH = 60;
    private static final int SYNC_PORT = 8765;

    private final SharedPreferences prefs;

    public SyncPreferences(Context context) {
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public String getLastSyncAt() {
        return prefs.getString(KEY_LAST_SYNC_AT, null);
    }

    public void setLastSyncAt(String lastSyncAt) {
        prefs.edit().putString(KEY_LAST_SYNC_AT, lastSyncAt).apply();
    }

    public String getWebappHost() {
        return prefs.getString(KEY_WEBAPP_HOST, null);
    }

    public void setWebappHost(String host) {
        prefs.edit().putString(KEY_WEBAPP_HOST, host).apply();
    }

    /**
     * User-configured fallback address (Tailscale IP or MagicDNS hostname) used when the LAN
     * subnet scan can't find the webapp — e.g. the phone is away from home on mobile data.
     * Unlike {@link #getWebappHost()}, this is never cleared automatically on sync failure.
     */
    public String getTailscaleHost() {
        return prefs.getString(KEY_TAILSCALE_HOST, null);
    }

    public void setTailscaleHost(String host) {
        prefs.edit().putString(KEY_TAILSCALE_HOST, host).apply();
    }

    /** Consecutive sync-tick failures (WiFi present but webapp unreachable); drives the backoff. */
    public int getFailureStreak() {
        return prefs.getInt(KEY_FAILURE_STREAK, 0);
    }

    public void setFailureStreak(int streak) {
        prefs.edit().putInt(KEY_FAILURE_STREAK, streak).apply();
    }

    /** CV-match score pill color thresholds (webapp-authoritative, mirrored via sync). */
    public int getCvMatchThresholdGreen() {
        return prefs.getInt(KEY_CV_MATCH_THRESHOLD_GREEN, DEFAULT_THRESHOLD_GREEN);
    }

    public int getCvMatchThresholdYellowLow() {
        return prefs.getInt(KEY_CV_MATCH_THRESHOLD_YELLOW_LOW, DEFAULT_THRESHOLD_YELLOW_LOW);
    }

    public int getCvMatchThresholdYellowHigh() {
        return prefs.getInt(KEY_CV_MATCH_THRESHOLD_YELLOW_HIGH, DEFAULT_THRESHOLD_YELLOW_HIGH);
    }

    public void setCvMatchThresholds(int green, int yellowLow, int yellowHigh) {
        prefs.edit()
            .putInt(KEY_CV_MATCH_THRESHOLD_GREEN, green)
            .putInt(KEY_CV_MATCH_THRESHOLD_YELLOW_LOW, yellowLow)
            .putInt(KEY_CV_MATCH_THRESHOLD_YELLOW_HIGH, yellowHigh)
            .apply();
    }

    /** "Hide applied & deleted" toggle on the Vacancies tab — local-only, mirrors the webapp's own toggle behavior. */
    public boolean isHideAppliedDeleted() {
        return prefs.getBoolean(KEY_HIDE_APPLIED_DELETED, false);
    }

    public void setHideAppliedDeleted(boolean value) {
        prefs.edit().putBoolean(KEY_HIDE_APPLIED_DELETED, value).apply();
    }

    public String buildBaseUrl(String host) {
        return "http://" + host + ":" + SYNC_PORT + "/";
    }

    public int getSyncPort() {
        return SYNC_PORT;
    }
}

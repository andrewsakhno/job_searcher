package com.jobsearcher.android.prefs;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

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
    private static final String KEY_VECTOR_SCORE_MIN_FILTER = "vector_score_min_filter";
    public static final int NO_VECTOR_SCORE_MIN_FILTER = -1;
    private static final String KEY_APP_LANGUAGE = "app_language";
    private static final String KEY_DISMISS_SWIPE_DIRECTION = "dismiss_swipe_direction";
    private static final String KEY_PENDING_ACK_JOB_IDS = "pending_ack_job_ids";
    private static final String KEY_GEMINI_API_KEY = "gemini_api_key";
    private static final String KEY_GEMINI_MODELS = "gemini_models";
    private static final String KEY_GEMINI_FREE_API_KEY = "gemini_free_api_key";
    private static final String KEY_GEMINI_FREE_MODELS = "gemini_free_models";
    private static final String KEY_KB_DIALOGUE_PROMPT = "kb_dialogue_prompt";
    private static final String KEY_KB_QUIZ_PROMPT = "kb_quiz_prompt";
    private static final String KEY_OPEN_KB_ENTRY_ID = "open_kb_entry_id";
    private static final String KEY_FCM_TOKEN = "fcm_token";
    private static final String KEY_FCM_TOKEN_REGISTERED = "fcm_token_registered";
    private static final String KEY_FACEBOOK_POSTS_DAYS_FILTER = "facebook_posts_days_filter";
    private static final String KEY_CLOCK_OFFSET_MS = "clock_offset_ms";
    private static final String KEY_OUTBOX_RECONCILED = "outbox_reconciled";
    private static final String KEY_RECOMMENDED_EXPIRY_DAYS = "recommended_expiry_days";
    /** Mirrors the server's own fallback — see {@code RecommendedExpiryService#DEFAULT_EXPIRY_DAYS}. */
    public static final int DEFAULT_RECOMMENDED_EXPIRY_DAYS = 3;
    public static final long NO_OPEN_KB_ENTRY = -1L;
    /** Mirrors the server's own fallback — see {@code SyncService#DEFAULT_FACEBOOK_POSTS_SYNC_DAYS}. */
    public static final int DEFAULT_FACEBOOK_POSTS_DAYS_FILTER = 3;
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

    /** Webapp clock minus device clock, learned from the last exchange — see SyncClock. */
    public long getClockOffsetMs() {
        return prefs.getLong(KEY_CLOCK_OFFSET_MS, 0L);
    }

    public void setClockOffsetMs(long offsetMs) {
        prefs.edit().putLong(KEY_CLOCK_OFFSET_MS, offsetMs).apply();
    }

    /** Whether the one-time vacancy/FB-post reconcile that seeds the outbox-based sync has completed. */
    public boolean isOutboxReconciled() {
        return prefs.getBoolean(KEY_OUTBOX_RECONCILED, false);
    }

    public void setOutboxReconciled(boolean reconciled) {
        prefs.edit().putBoolean(KEY_OUTBOX_RECONCILED, reconciled).apply();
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

    /**
     * Min vector-match % ({@code VacancyEntity#cvMatchVectorScore}) shown on the Vacancies tab —
     * local-only stepper, mirrors the webapp's own "V >=" filter next to its vacancy count
     * ({@code VacanciesController#PROP_MIN_VECTOR_SCORE}) but not synced between them (each device
     * keeps its own threshold, like {@link #isHideAppliedDeleted()}). {@link
     * #NO_VECTOR_SCORE_MIN_FILTER} means the filter is off.
     */
    public int getVectorScoreMinFilter() {
        return prefs.getInt(KEY_VECTOR_SCORE_MIN_FILTER, NO_VECTOR_SCORE_MIN_FILTER);
    }

    public void setVectorScoreMinFilter(int value) {
        prefs.edit().putInt(KEY_VECTOR_SCORE_MIN_FILTER, value).apply();
    }

    /**
     * "За, дней" filter on the FB Groups tab — how many days back the scoped {@code POST
     * /api/sync/facebook-posts} pull-to-refresh and the facebook-posts leg of a full sync ask the
     * webapp for (see {@code SyncManager#buildRequest}/{@code #syncFacebookPostsOnly}). Local-only,
     * like {@link #getVectorScoreMinFilter()} — each device keeps its own value. Defaults to
     * {@link #DEFAULT_FACEBOOK_POSTS_DAYS_FILTER}, matching the server's own fallback when this isn't sent.
     */
    public int getFacebookPostsDaysFilter() {
        return prefs.getInt(KEY_FACEBOOK_POSTS_DAYS_FILTER, DEFAULT_FACEBOOK_POSTS_DAYS_FILTER);
    }

    public void setFacebookPostsDaysFilter(int days) {
        prefs.edit().putInt(KEY_FACEBOOK_POSTS_DAYS_FILTER, days).apply();
    }

    /**
     * Days after which a vacancy's "recommended" flag auto-clears. Unlike the local-only filters above,
     * the webapp owns the job: this value is sent on every sync ({@code SyncRequest#recommendedExpiryDays})
     * and the server applies it (see {@code RecommendedExpiryService}). Defaults to
     * {@link #DEFAULT_RECOMMENDED_EXPIRY_DAYS}, matching the server's own fallback.
     */
    public int getRecommendedExpiryDays() {
        return prefs.getInt(KEY_RECOMMENDED_EXPIRY_DAYS, DEFAULT_RECOMMENDED_EXPIRY_DAYS);
    }

    public void setRecommendedExpiryDays(int days) {
        prefs.edit().putInt(KEY_RECOMMENDED_EXPIRY_DAYS, days).apply();
    }

    /** UI language ("en"/"ru"), applied via LocaleHelper.wrap() in MainActivity.attachBaseContext.
     *  Local-only, like the other device-specific prefs in this class. Defaults to the device's
     *  own language when it's Russian, English otherwise. */
    public String getAppLanguage() {
        String deviceDefault = "ru".equals(Locale.getDefault().getLanguage()) ? "ru" : "en";
        return prefs.getString(KEY_APP_LANGUAGE, deviceDefault);
    }

    public void setAppLanguage(String language) {
        prefs.edit().putString(KEY_APP_LANGUAGE, language).apply();
    }

    /** Which swipe direction dismisses a vacancy card on the Vacancies tab ("LEFT"/"RIGHT"). */
    public String getDismissSwipeDirection() {
        return prefs.getString(KEY_DISMISS_SWIPE_DIRECTION, "LEFT");
    }

    public void setDismissSwipeDirection(String direction) {
        prefs.edit().putString(KEY_DISMISS_SWIPE_DIRECTION, direction).apply();
    }

    /**
     * jobIds from the last sync response's {@code vacancies} delta, not yet confirmed applied to
     * the webapp (sent back as {@code acknowledgedVacancyJobIds} on the next request). Left
     * untouched if a sync attempt fails after this was set, so the same set is resent on the next
     * attempt — matches the server's at-least-once, idempotent-apply delivery design.
     */
    public Set<String> getPendingAckJobIds() {
        return new HashSet<>(prefs.getStringSet(KEY_PENDING_ACK_JOB_IDS, Collections.emptySet()));
    }

    public void setPendingAckJobIds(Set<String> jobIds) {
        prefs.edit().putStringSet(KEY_PENDING_ACK_JOB_IDS, jobIds).apply();
    }

    /**
     * Gemini API key mirrored from {@code /llm-config} on every sync — lets the AI Assistant tab
     * call Gemini's {@code generateContent} directly from the phone, independent of the webapp
     * being reachable. Same trust boundary as the rest of this device-local, single-user store
     * (unencrypted, like the local Room DB); the key never leaves the device except to Google.
     */
    public String getGeminiApiKey() {
        return prefs.getString(KEY_GEMINI_API_KEY, "");
    }

    /** The paid-tier Gemini model cascade (heaviest first, stripped {@code models/} prefix) mirrored alongside {@link #getGeminiApiKey()}. */
    public List<String> getGeminiModels() {
        return csvToList(KEY_GEMINI_MODELS);
    }

    /** Free-tier Gemini API key (own key, separate from {@link #getGeminiApiKey()}) — mirrors the webapp's free/paid tier design; tried first by {@code GeminiDialogueEngine}. */
    public String getGeminiFreeApiKey() {
        return prefs.getString(KEY_GEMINI_FREE_API_KEY, "");
    }

    /** The free-tier Gemini model cascade (heaviest first, stripped {@code models/} prefix) mirrored alongside {@link #getGeminiFreeApiKey()}. */
    public List<String> getGeminiFreeModels() {
        return csvToList(KEY_GEMINI_FREE_MODELS);
    }

    private List<String> csvToList(String key) {
        String csv = prefs.getString(key, "");
        if (csv.isEmpty()) return Collections.emptyList();
        return Arrays.asList(csv.split(","));
    }

    /** Current effective Knowledge Bank dialogue prompt, mirrored so the on-device dialogue engine builds the same prompt as the webapp. */
    public String getKbDialoguePrompt() {
        return prefs.getString(KEY_KB_DIALOGUE_PROMPT, "");
    }

    /** Current effective Knowledge Bank reinforcement-quiz prompt — used instead of {@link #getKbDialoguePrompt()} when running a turn against a {@code LEARNT} entry. */
    public String getKbQuizPrompt() {
        return prefs.getString(KEY_KB_QUIZ_PROMPT, "");
    }

    public void setGeminiConfig(String apiKey, List<String> models, String freeApiKey, List<String> freeModels,
                                 String kbDialoguePrompt, String kbQuizPrompt) {
        prefs.edit()
            .putString(KEY_GEMINI_API_KEY, apiKey != null ? apiKey : "")
            .putString(KEY_GEMINI_MODELS, models != null ? String.join(",", models) : "")
            .putString(KEY_GEMINI_FREE_API_KEY, freeApiKey != null ? freeApiKey : "")
            .putString(KEY_GEMINI_FREE_MODELS, freeModels != null ? String.join(",", freeModels) : "")
            .putString(KEY_KB_DIALOGUE_PROMPT, kbDialoguePrompt != null ? kbDialoguePrompt : "")
            .putString(KEY_KB_QUIZ_PROMPT, kbQuizPrompt != null ? kbQuizPrompt : "")
            .apply();
    }

    /**
     * The Knowledge Bank entry whose dialogue is currently on screen, if any — survives
     * {@link com.jobsearcher.android.ui.aiassistant.AiAssistantFragment} being torn down and
     * recreated when the user navigates to another tab/drawer page and back, so the dialogue
     * reopens automatically instead of dropping back to the queue mid-conversation.
     */
    public long getOpenKbEntryId() {
        return prefs.getLong(KEY_OPEN_KB_ENTRY_ID, NO_OPEN_KB_ENTRY);
    }

    public void setOpenKbEntryId(long entryId) {
        prefs.edit().putLong(KEY_OPEN_KB_ENTRY_ID, entryId).apply();
    }

    /**
     * FCM registration token — saved instantly (no network needed) from {@code FcmService#onNewToken},
     * then pushed to the webapp opportunistically once a sync round-trip proves the host is reachable
     * (see {@code SyncManager#syncNow}), since {@code FcmService} running its own LAN/Tailscale
     * resolution independently would just duplicate work {@code SyncManager} already does on its own
     * schedule. {@link #isFcmTokenRegistered()} tracks whether that push has actually succeeded yet.
     */
    public String getFcmToken() {
        return prefs.getString(KEY_FCM_TOKEN, null);
    }

    public void setFcmToken(String token) {
        prefs.edit().putString(KEY_FCM_TOKEN, token).putBoolean(KEY_FCM_TOKEN_REGISTERED, false).apply();
    }

    public boolean isFcmTokenRegistered() {
        return prefs.getBoolean(KEY_FCM_TOKEN_REGISTERED, false);
    }

    public void setFcmTokenRegistered(boolean registered) {
        prefs.edit().putBoolean(KEY_FCM_TOKEN_REGISTERED, registered).apply();
    }

    public String buildBaseUrl(String host) {
        return "http://" + host + ":" + SYNC_PORT + "/";
    }

    public int getSyncPort() {
        return SYNC_PORT;
    }
}

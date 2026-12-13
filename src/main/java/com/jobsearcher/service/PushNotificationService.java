package com.jobsearcher.service;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.messaging.AndroidConfig;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.Message;
import com.google.firebase.messaging.MessagingErrorCode;
import com.google.firebase.messaging.Notification;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.model.LinkedinReadyDraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

/**
 * Server-initiated FCM push telling the Android app a {@link LinkedinReadyDraft} is ready — the
 * candidate's phone is meant to be alerted the instant the model answers, whether or not the app
 * happens to be open or on the same network as the webapp (unlike the LAN/Tailscale-only sync
 * round-trip in {@code SyncService}, FCM push is an outbound HTTPS call to Google, so it works
 * regardless of the phone's reachability from here).
 *
 * <p>Follows the same DB-stored-credentials convention as {@code UserGmailCredentials} (there's no
 * {@code creds/} volume mount into the Docker image — see {@code Dockerfile} — so a filesystem
 * credential path would silently never exist in prod): the Firebase project's service-account JSON
 * is pasted once into {@link #SERVICE_ACCOUNT_KEY} via {@code /prompts}' "LinkedIn Chat Reply" tab,
 * and the Android app's own FCM registration token lives in {@link #DEVICE_TOKEN_KEY}, refreshed on
 * every app-side token rotation via {@code POST /api/sync/push-token}. Either being unset makes this
 * a no-op (mirrors {@link TelegramNotificationService}'s "not configured, skipping" posture) —
 * nothing in the rest of the app depends on push actually succeeding.
 */
@Service
public class PushNotificationService {

    private static final Logger log = LoggerFactory.getLogger(PushNotificationService.class);

    public static final String SERVICE_ACCOUNT_KEY = "firebase_service_account_json";
    public static final String DEVICE_TOKEN_KEY = "android_fcm_token";

    private static final String FIREBASE_APP_NAME = "job-searcher-push";
    private static final int BODY_PREVIEW_CHARS = 120;

    /**
     * FCM queues an undelivered push (default TTL 4 weeks) and flushes the whole backlog the moment
     * the phone reconnects — without a short TTL, a candidate who's offline for a day gets hit with a
     * pile of now-stale "reply ready"/"needs your answer" notifications for drafts that may have since
     * been sent or resolved another way. Capped to 1 hour: worth alerting for if delivered promptly,
     * otherwise the next periodic {@code SyncManager} tick picks up the current state anyway.
     */
    private static final int PUSH_TTL_SECONDS = 3600;

    private final JsPropertyManager jsPropertyManager;

    private volatile FirebaseApp firebaseApp;
    private volatile String cachedServiceAccountJson;

    public PushNotificationService(JsPropertyManager jsPropertyManager) {
        this.jsPropertyManager = jsPropertyManager;
    }

    /** Fire-and-forget: called right after {@link LinkedinReadyDraft} is persisted, on the LLM worker thread. */
    public void notifyLinkedinDraftReady(LinkedinReadyDraft draft) {
        String token = deviceToken();
        if (token == null) {
            log.debug("No Android FCM token registered, skipping push for LinkedIn draft {}", draft.getId());
            return;
        }
        FirebaseMessaging messaging = resolveMessaging();
        if (messaging == null) {
            return;
        }

        String contact = draft.getContactName();
        String title = (contact == null || contact.isBlank())
                ? "LinkedIn reply ready to send"
                : "Reply ready for " + contact;
        String body = preview(draft.textToSend());

        Message message = Message.builder()
                .setToken(token)
                .setNotification(Notification.builder().setTitle(title).setBody(body).build())
                .setAndroidConfig(AndroidConfig.builder()
                        .setTtl(PUSH_TTL_SECONDS * 1000L)
                        .setCollapseKey("linkedin_ready_draft")
                        .setPriority(AndroidConfig.Priority.HIGH)
                        .build())
                .putData("type", "linkedin_ready_draft")
                .putData("draftId", String.valueOf(draft.getId()))
                .build();

        try {
            messaging.send(message);
        } catch (FirebaseMessagingException e) {
            if (e.getMessagingErrorCode() == MessagingErrorCode.UNREGISTERED) {
                log.info("Android FCM token is stale (app reinstalled/uninstalled) — clearing it");
                jsPropertyManager.save(new JsProperty(DEVICE_TOKEN_KEY, ""));
            } else {
                log.error("Failed to send FCM push for LinkedIn draft {}: {}", draft.getId(), e.getMessage());
            }
        } catch (Exception e) {
            log.error("Failed to send FCM push for LinkedIn draft {}", draft.getId(), e);
        }
    }

    /**
     * Fire-and-forget counterpart to {@link #notifyLinkedinDraftReady} for a {@link LinkedinReadyDraft}
     * that came back low-confidence from a request with no live side panel watching for it (Auto-Check,
     * or a background watch like managed-contact/current-user continuation) — see
     * {@link LinkedinReadyDraft#isNeedsAnswer()}. Same {@code draftId}/tap-target data shape as a ready
     * draft (Android's {@code FcmService} opens the same LinkedIn Notifications tab row either way, it
     * just renders in its question shape instead of its actionable-draft shape), only the title/body
     * differ, and the data {@code type} tells the app which copy to show without needing the
     * notification payload's own title/body round-tripped back.
     */
    public void notifyLinkedinQuestionPending(LinkedinReadyDraft question) {
        String token = deviceToken();
        if (token == null) {
            log.debug("No Android FCM token registered, skipping push for LinkedIn question {}", question.getId());
            return;
        }
        FirebaseMessaging messaging = resolveMessaging();
        if (messaging == null) {
            return;
        }

        String contact = question.getContactName();
        String title = (contact == null || contact.isBlank())
                ? "LinkedIn — needs your answer"
                : contact + " asked something — needs your answer";
        String body = preview(question.getInterpretation());

        Message message = Message.builder()
                .setToken(token)
                .setNotification(Notification.builder().setTitle(title).setBody(body).build())
                .setAndroidConfig(AndroidConfig.builder()
                        .setTtl(PUSH_TTL_SECONDS * 1000L)
                        .setCollapseKey("linkedin_pending_question")
                        .setPriority(AndroidConfig.Priority.HIGH)
                        .build())
                .putData("type", "linkedin_pending_question")
                .putData("draftId", String.valueOf(question.getId()))
                .build();

        try {
            messaging.send(message);
        } catch (FirebaseMessagingException e) {
            if (e.getMessagingErrorCode() == MessagingErrorCode.UNREGISTERED) {
                log.info("Android FCM token is stale (app reinstalled/uninstalled) — clearing it");
                jsPropertyManager.save(new JsProperty(DEVICE_TOKEN_KEY, ""));
            } else {
                log.error("Failed to send FCM push for LinkedIn question {}: {}", question.getId(), e.getMessage());
            }
        } catch (Exception e) {
            log.error("Failed to send FCM push for LinkedIn question {}", question.getId(), e);
        }
    }

    private String deviceToken() {
        return jsPropertyManager.findById(DEVICE_TOKEN_KEY)
                .map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(null);
    }

    private String preview(String text) {
        if (text == null) return "";
        return text.length() > BODY_PREVIEW_CHARS ? text.substring(0, BODY_PREVIEW_CHARS) + "…" : text;
    }

    /**
     * Lazily builds (and rebuilds, if the stored JSON changed since last time — e.g. the candidate
     * pasted a new service account) a {@link FirebaseMessaging} client. Returns {@code null} and logs
     * once if the stored JSON is missing/unparseable, rather than throwing — push is best-effort.
     */
    private synchronized FirebaseMessaging resolveMessaging() {
        String json = jsPropertyManager.findById(SERVICE_ACCOUNT_KEY)
                .map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(null);
        if (json == null) {
            log.debug("No Firebase service account configured, skipping push");
            return null;
        }
        if (firebaseApp != null && json.equals(cachedServiceAccountJson)) {
            return FirebaseMessaging.getInstance(firebaseApp);
        }
        try {
            for (FirebaseApp existing : FirebaseApp.getApps()) {
                if (FIREBASE_APP_NAME.equals(existing.getName())) {
                    existing.delete();
                }
            }
            GoogleCredentials credentials = GoogleCredentials.fromStream(
                    new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
            FirebaseOptions options = FirebaseOptions.builder().setCredentials(credentials).build();
            firebaseApp = FirebaseApp.initializeApp(options, FIREBASE_APP_NAME);
            cachedServiceAccountJson = json;
            return FirebaseMessaging.getInstance(firebaseApp);
        } catch (Exception e) {
            log.error("Firebase service account JSON on /prompts is invalid — push disabled: {}", e.getMessage());
            return null;
        }
    }
}

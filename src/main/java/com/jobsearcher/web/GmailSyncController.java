package com.jobsearcher.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.manager.UserGmailCredentialsManager;
import com.jobsearcher.manager.UserManager;
import com.jobsearcher.service.GmailOAuthService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.view.RedirectView;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Read-only Gmail OAuth2 "connect" flow (phase 1 — authorization plumbing only; no message reading,
 * which is a separate future task). Drives the browser through Google's installed-app
 * loopback-redirect consent flow and, on callback, hands the code to {@link GmailOAuthService} to be
 * exchanged for a durable refresh token. Credentials + token are stored per user in
 * {@code user_gmail_credentials} (the DB-backed replacement for the old disk-file
 * {@code creds/client_secret_*.json} approach).
 *
 * <p>All endpoints resolve the current user's real integer id at runtime via
 * {@link UserManager#getDefaultUserId()} (the single seeded {@code users} row) — the seam a future
 * multi-user rollout swaps out: a real logged-in user's id would be plugged in at this controller layer
 * from the session; nothing below it needs to change.
 *
 * <p>Endpoints:
 * <ul>
 *   <li>{@code POST /api/gmail-sync/credentials} — multipart upload of the Google client_secret JSON;
 *       extracts {@code installed}/{@code web} → {@code client_id}/{@code client_secret} and stores just
 *       those two fields (never the file itself). Clean 4xx JSON on any bad input.</li>
 *   <li>{@code GET /api/gmail-sync/oauth/start} — 302-redirects the browser to Google's consent screen
 *       (or 4xx JSON if no client credentials have been uploaded yet).</li>
 *   <li>{@code GET /api/gmail-sync/oauth/callback} — Google redirects back here with {@code code};
 *       exchanges it, then redirects to {@code /llm-config} (where the UI card lives) with a
 *       {@code gmailConnected}/{@code gmailError} flag for a one-time toast.</li>
 *   <li>{@code GET /api/gmail-sync/status} — {@code {configured, connected}} for the settings UI.</li>
 *   <li>{@code POST /api/gmail-sync/disconnect} — clears the stored refresh token (204).</li>
 * </ul>
 *
 * <p>The loopback redirect URI is derived from the running app's {@code server.port} (8080) —
 * {@code http://localhost:8080/api/gmail-sync/oauth/callback}. Google's authorization server matches
 * this against the bare {@code http://localhost} registered for a "Desktop" client (RFC 8252
 * loopback-IP flow accepts any port/path), so nothing needs changing in Google Cloud Console.
 */
@Controller
public class GmailSyncController {

    private static final Logger log = LoggerFactory.getLogger(GmailSyncController.class);

    /** Must exactly match Google Cloud "Desktop app" client's loopback allowance; port mirrors application.yml server.port. */
    private static final String REDIRECT_URI = "http://localhost:8080/api/gmail-sync/oauth/callback";

    /** Page hosting the "Gmail Sync (preview)" UI card — the callback lands the browser back here. */
    private static final String UI_RETURN_PAGE = "/llm-config";

    private final GmailOAuthService oauthService;
    private final UserGmailCredentialsManager credentialsManager;
    private final UserManager userManager;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public GmailSyncController(GmailOAuthService oauthService, UserGmailCredentialsManager credentialsManager,
                              UserManager userManager) {
        this.oauthService = oauthService;
        this.credentialsManager = credentialsManager;
        this.userManager = userManager;
    }

    /**
     * Multipart upload of the Google "Desktop app" client_secret JSON. Parses it tolerantly (the same
     * {@code installed}-or-{@code web} shape logic the deleted {@code GmailCredentialsConfig} used),
     * extracts {@code client_id}/{@code client_secret}, validates both are non-blank and stores only
     * those two fields against the user. The file's raw bytes are never persisted. Any bad input
     * (missing file, unparseable JSON, wrong shape, missing fields) returns a clean 4xx JSON
     * {@code {"error": "..."}} — never a raw 500/stack trace to the browser.
     */
    @PostMapping("/api/gmail-sync/credentials")
    @ResponseBody
    public ResponseEntity<?> uploadCredentials(@RequestParam(value = "file", required = false) MultipartFile file) {
        if (file == null || file.isEmpty()) {
            return badRequest("No credentials file was uploaded.");
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(file.getBytes());
        } catch (Exception e) {
            return badRequest("Could not parse the uploaded file as JSON.");
        }
        // Google "Desktop app" clients nest everything under "installed"; be tolerant of a "web" shape too.
        JsonNode obj = root.has("installed") ? root.get("installed")
                : root.has("web") ? root.get("web") : null;
        if (obj == null) {
            return badRequest("The file has no 'installed' (or 'web') object — not a Google client_secret JSON.");
        }
        String clientId = obj.path("client_id").asText("");
        String clientSecret = obj.path("client_secret").asText("");
        if (clientId.isBlank() || clientSecret.isBlank()) {
            return badRequest("The file is missing client_id and/or client_secret.");
        }
        Long userId = userManager.getDefaultUserId();
        credentialsManager.saveClientCredentials(userId, clientId, clientSecret);
        // client_id is not a secret (it ships in the browser redirect); client_secret is never logged.
        log.info("Gmail OAuth: client credentials uploaded for user '{}' (client_id prefix: {}…)",
                userId, clientId.substring(0, Math.min(12, clientId.length())));
        return ResponseEntity.noContent().build();
    }

    /** Full-page navigation target: redirects the browser to Google's consent screen. */
    @GetMapping("/api/gmail-sync/oauth/start")
    public Object start() {
        Long userId = userManager.getDefaultUserId();
        if (!credentialsManager.hasClientCredentials(userId)) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "No Gmail credentials uploaded yet; upload the Google "
                            + "client_secret_*.json first."));
        }
        String authUrl = oauthService.buildAuthorizationUrl(userId, REDIRECT_URI);
        return new RedirectView(authUrl);
    }

    /** Google redirects here after consent with {@code code} (+ {@code state}) or an {@code error}. */
    @GetMapping("/api/gmail-sync/oauth/callback")
    public RedirectView callback(@RequestParam(required = false) String code,
                                 @RequestParam(required = false) String state,
                                 @RequestParam(required = false) String error) {
        if (error != null && !error.isBlank()) {
            log.warn("Gmail OAuth: consent screen returned error '{}'", error);
            return returnWithError("Google returned: " + error);
        }
        if (code == null || code.isBlank()) {
            return returnWithError("No authorization code was returned by Google.");
        }
        Long userId = userManager.getDefaultUserId();
        if (!oauthService.isValidState(userId, state)) {
            log.warn("Gmail OAuth: callback state mismatch (possible CSRF or a stale/expired connect attempt)");
            return returnWithError("State mismatch; please retry the connect from the settings page.");
        }
        try {
            oauthService.exchangeCodeForTokens(userId, code, REDIRECT_URI);
            return new RedirectView(UI_RETURN_PAGE + "?gmailConnected=true");
        } catch (Exception e) {
            log.warn("Gmail OAuth: token exchange failed", e);
            return returnWithError(e.getMessage());
        }
    }

    /** Settings-UI poll: whether client credentials were uploaded and whether a refresh token is stored. */
    @GetMapping("/api/gmail-sync/status")
    @ResponseBody
    public Map<String, Boolean> status() {
        Long userId = userManager.getDefaultUserId();
        return Map.of(
                "configured", credentialsManager.hasClientCredentials(userId),
                "connected", oauthService.isConnected(userId));
    }

    /** Clears the stored refresh token (the "Disconnect" button). */
    @PostMapping("/api/gmail-sync/disconnect")
    @ResponseBody
    public ResponseEntity<Void> disconnect() {
        oauthService.disconnect(userManager.getDefaultUserId());
        return ResponseEntity.noContent().build();
    }

    private ResponseEntity<Map<String, String>> badRequest(String message) {
        return ResponseEntity.badRequest().body(Map.of("error", message));
    }

    private RedirectView returnWithError(String message) {
        String encoded = URLEncoder.encode(message == null ? "unknown error" : message, StandardCharsets.UTF_8);
        return new RedirectView(UI_RETURN_PAGE + "?gmailError=" + encoded);
    }
}

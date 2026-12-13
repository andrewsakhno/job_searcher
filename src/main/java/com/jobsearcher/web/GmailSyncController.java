package com.jobsearcher.web;

import com.jobsearcher.manager.UserGmailCredentialsManager;
import com.jobsearcher.manager.UserManager;
import com.jobsearcher.service.mail.GmailImapConnection;
import jakarta.mail.MessagingException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Gmail connection settings for IMAP/SMTP: the account address + a Google app password. Saving first performs
 * a real IMAP login so a wrong password is rejected immediately. The password is never returned or logged.
 *
 * <ul>
 *   <li>{@code POST /api/gmail-sync/credentials} — JSON {@code {email, appPassword}}; 204, or 400 with {@code error}.</li>
 *   <li>{@code GET /api/gmail-sync/status} — {@code {connected, email}}.</li>
 *   <li>{@code POST /api/gmail-sync/disconnect} — deletes the stored login (204).</li>
 * </ul>
 */
@RestController
public class GmailSyncController {

    private static final Logger log = LoggerFactory.getLogger(GmailSyncController.class);

    private static final String KEY_ERROR = "error";
    private static final String KEY_CONNECTED = "connected";
    private static final String KEY_EMAIL = "email";
    /** Google shows app passwords as four groups of four letters; spaces are cosmetic. */
    private static final String APP_PASSWORD_SPACES = "\\s+";

    public record CredentialsRequest(String email, String appPassword) {}

    private final UserGmailCredentialsManager credentialsManager;
    private final GmailImapConnection imapConnection;
    private final UserManager userManager;

    public GmailSyncController(UserGmailCredentialsManager credentialsManager, GmailImapConnection imapConnection,
                               UserManager userManager) {
        this.credentialsManager = credentialsManager;
        this.imapConnection = imapConnection;
        this.userManager = userManager;
    }

    @PostMapping("/api/gmail-sync/credentials")
    public ResponseEntity<?> saveCredentials(@RequestBody CredentialsRequest request) {
        String email = request.email() == null ? "" : request.email().trim();
        String appPassword = request.appPassword() == null ? "" : request.appPassword().replaceAll(APP_PASSWORD_SPACES, "");
        if (email.isEmpty() || appPassword.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of(KEY_ERROR, "Email and app password are required."));
        }
        try {
            imapConnection.verifyLogin(email, appPassword);
        } catch (MessagingException e) {
            log.warn("Gmail IMAP: login check failed for {}: {}", email, e.getMessage());
            return ResponseEntity.badRequest().body(Map.of(KEY_ERROR,
                    "Gmail login failed: " + e.getMessage() + " (use an app password, not the account password)"));
        }
        credentialsManager.save(userManager.getDefaultUserId(), email, appPassword);
        imapConnection.disconnect();
        log.info("Gmail IMAP/SMTP: credentials saved for {}", email);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/api/gmail-sync/status")
    public Map<String, Object> status() {
        Map<String, Object> body = new LinkedHashMap<>();
        credentialsManager.findComplete(userManager.getDefaultUserId()).ifPresentOrElse(
                row -> {
                    body.put(KEY_CONNECTED, true);
                    body.put(KEY_EMAIL, row.getEmail());
                },
                () -> body.put(KEY_CONNECTED, false));
        return body;
    }

    @PostMapping("/api/gmail-sync/disconnect")
    public ResponseEntity<Void> disconnect() {
        credentialsManager.clear(userManager.getDefaultUserId());
        imapConnection.disconnect();
        return ResponseEntity.noContent().build();
    }
}

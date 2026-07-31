package com.jobsearcher.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.manager.UserGmailCredentialsManager;
import com.jobsearcher.model.UserGmailCredentials;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Read-only Gmail OAuth2 "connect" plumbing — phase 1 of the planned Gmail-scanning feature (scanning
 * job-application replies is a separate future task; this class does <strong>no</strong> message
 * fetching). It drives the standard Google installed-app (loopback-redirect) authorization-code flow
 * using nothing but the shared {@link RestTemplate} and Jackson — the same "talk to an external HTTP
 * API directly, no heavy SDK" approach {@code service/llm/} uses for Gemini, so no
 * {@code google-api-client} dependency is pulled in.
 *
 * <p><strong>Per-user, DB-backed.</strong> Both the OAuth client credentials (client id/secret,
 * uploaded through the UI) and the durable <strong>refresh token</strong> live in
 * {@code user_gmail_credentials}, accessed via {@link UserGmailCredentialsManager} and keyed by a
 * {@code userId} threaded through every public method — replacing the old disk-file
 * {@code GmailCredentialsConfig} + {@code js_properties} global storage. Google's fixed
 * {@code auth_uri}/{@code token_uri} endpoints are code constants ({@link #AUTH_URI}/{@link #TOKEN_URI})
 * since they are identical for every OAuth client — only client id/secret vary per user.
 *
 * <p>Access tokens themselves are deliberately <em>not</em> cached/expiry-tracked here —
 * {@link #getAccessToken(Long)} does the raw refresh-token exchange each call; a caching layer can be
 * added in phase 2 if profiling shows it is needed.
 */
@Service
public class GmailOAuthService {

    private static final Logger log = LoggerFactory.getLogger(GmailOAuthService.class);

    /** Google's fixed OAuth2 authorization endpoint — identical for every client, so a code constant. */
    public static final String AUTH_URI = "https://accounts.google.com/o/oauth2/auth";

    /** Google's fixed OAuth2 token endpoint — identical for every client, so a code constant. */
    public static final String TOKEN_URI = "https://oauth2.googleapis.com/token";

    /** Read-only Gmail scope — enough to list/read messages later, never to send or modify. */
    public static final String GMAIL_READONLY_SCOPE = "https://www.googleapis.com/auth/gmail.readonly";

    private final UserGmailCredentialsManager credentialsManager;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final SecureRandom random = new SecureRandom();

    /**
     * The last {@code state} value handed to Google in {@link #buildAuthorizationUrl}, per user, checked
     * on callback for a cheap CSRF guard. A tiny per-user map now that the class is multi-user shaped
     * (still only one user in practice); no session-scoped store is warranted. Not persisted: a restart
     * mid-flow simply means the user re-clicks "Connect".
     */
    private final Map<Long, String> pendingStateByUser = new ConcurrentHashMap<>();

    public GmailOAuthService(UserGmailCredentialsManager credentialsManager, RestTemplate restTemplate) {
        this.credentialsManager = credentialsManager;
        this.restTemplate = restTemplate;
    }

    /**
     * Builds the Google consent-screen URL the browser is redirected to for the given user.
     * {@code access_type=offline} is required to receive a refresh token at all; {@code prompt=consent}
     * forces Google to re-issue one even if this exact client was authorized before (without it, a
     * second connect attempt can silently omit {@code refresh_token}). A random {@code state} is
     * generated and remembered here for the callback to verify.
     *
     * @param userId      whose uploaded client id is used to build the URL
     * @param redirectUri the loopback redirect this app will handle the callback on — must exactly
     *                    match the one later passed to {@link #exchangeCodeForTokens}
     * @throws IllegalStateException if the user has no uploaded client credentials (callers should
     *                               check {@link UserGmailCredentialsManager#hasClientCredentials} first
     *                               and return a clean 4xx)
     */
    public String buildAuthorizationUrl(Long userId, String redirectUri) {
        UserGmailCredentials creds = requireClientCredentials(userId);
        String state = newState();
        pendingStateByUser.put(userId, state);
        return UriComponentsBuilder.fromUriString(AUTH_URI)
                .queryParam("client_id", creds.getClientId())
                .queryParam("redirect_uri", redirectUri)
                .queryParam("response_type", "code")
                .queryParam("scope", GMAIL_READONLY_SCOPE)
                .queryParam("access_type", "offline")
                .queryParam("prompt", "consent")
                .queryParam("state", state)
                .build()
                .encode()
                .toUriString();
    }

    /** Whether the given callback {@code state} matches the one issued by this user's last {@link #buildAuthorizationUrl}. */
    public boolean isValidState(Long userId, String state) {
        String pending = pendingStateByUser.get(userId);
        return pending != null && pending.equals(state);
    }

    /**
     * Exchanges the authorization {@code code} for tokens ({@code grant_type=authorization_code}) and
     * durably persists the returned {@code refresh_token} against the user. Fails loudly (throws
     * {@link IllegalStateException}) if Google's response carries no {@code refresh_token} rather than
     * overwriting a previously-good stored token with null — a missing refresh token usually means
     * {@code prompt=consent}/{@code access_type=offline} did not take effect and the connect must be retried.
     *
     * @param redirectUri must be byte-for-byte the same redirect_uri used to obtain the code
     * @return the fresh access token from this exchange (handy for an immediate phase-2 sanity call;
     *         not stored — only the refresh token is durable)
     */
    public String exchangeCodeForTokens(Long userId, String code, String redirectUri) {
        UserGmailCredentials creds = requireClientCredentials(userId);
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("code", code);
        form.add("client_id", creds.getClientId());
        form.add("client_secret", creds.getClientSecret());
        form.add("redirect_uri", redirectUri);
        form.add("grant_type", "authorization_code");

        JsonNode tokens = postForm(form);
        String refreshToken = tokens.path("refresh_token").asText("");
        if (refreshToken.isBlank()) {
            throw new IllegalStateException("Google did not return a refresh_token — Gmail was not connected. "
                    + "This usually means consent was not re-granted; please retry the connect flow.");
        }
        credentialsManager.saveRefreshToken(userId, refreshToken);
        pendingStateByUser.remove(userId);
        log.info("Gmail OAuth: refresh token stored for user '{}', Gmail is now connected (read-only)", userId);
        return tokens.path("access_token").asText("");
    }

    /** {@code true} when a non-blank refresh token is currently stored for the user. */
    public boolean isConnected(Long userId) {
        return credentialsManager.hasRefreshToken(userId);
    }

    /** Clears the user's stored refresh token, backing the "Disconnect" button — keeps the client
     *  id/secret so the user can reconnect without re-uploading the credentials file. */
    public void disconnect(Long userId) {
        credentialsManager.clearRefreshToken(userId);
        pendingStateByUser.remove(userId);
        log.info("Gmail OAuth: refresh token cleared for user '{}', Gmail disconnected", userId);
    }

    /**
     * Minimal phase-2 groundwork: exchanges the user's stored refresh token for a fresh access token
     * ({@code grant_type=refresh_token}). Intentionally uncached — one raw token exchange per call; a
     * caching/expiry layer is out of scope for this connect-only task.
     *
     * @throws IllegalStateException if the user has no client credentials or no refresh token stored
     */
    public String getAccessToken(Long userId) {
        UserGmailCredentials creds = requireClientCredentials(userId);
        String refreshToken = creds.getRefreshToken();
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new IllegalStateException("Gmail is not connected — no refresh token stored for user '" + userId + "'");
        }

        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("client_id", creds.getClientId());
        form.add("client_secret", creds.getClientSecret());
        form.add("refresh_token", refreshToken);
        form.add("grant_type", "refresh_token");

        return postForm(form).path("access_token").asText("");
    }

    /** Loads the user's credentials row, throwing clearly if client id/secret were never uploaded. */
    private UserGmailCredentials requireClientCredentials(Long userId) {
        UserGmailCredentials creds = credentialsManager.findByUserId(userId).orElse(null);
        if (creds == null || creds.getClientId() == null || creds.getClientId().isBlank()
                || creds.getClientSecret() == null || creds.getClientSecret().isBlank()) {
            throw new IllegalStateException("No Gmail client credentials uploaded for user '" + userId
                    + "' — upload the Google client_secret_*.json first.");
        }
        return creds;
    }

    /** POSTs a form-encoded body to the token endpoint and parses the JSON response into a tree. */
    private JsonNode postForm(MultiValueMap<String, String> form) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        HttpEntity<MultiValueMap<String, String>> request = new HttpEntity<>(form, headers);
        try {
            String body = restTemplate.postForObject(TOKEN_URI, request, String.class);
            return objectMapper.readTree(body == null ? "{}" : body);
        } catch (Exception e) {
            throw new IllegalStateException("Gmail OAuth token exchange failed: " + e.getMessage(), e);
        }
    }

    /** A URL-safe, unpadded random string for the OAuth {@code state} parameter. */
    private String newState() {
        byte[] bytes = new byte[24];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}

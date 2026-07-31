package com.jobsearcher.manager;

import com.jobsearcher.model.UserGmailCredentials;
import com.jobsearcher.repository.UserGmailCredentialsRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * {@code @Transactional} wrapper over {@link UserGmailCredentialsRepository} — the single write/read
 * surface for a user's Gmail OAuth client credentials + refresh token (the DB-backed replacement for
 * the old {@code GmailCredentialsConfig}/{@code js_properties} storage). Every upsert operates on the
 * one row keyed by {@code userId}, preserving whichever fields it doesn't touch.
 */
@Service
@Transactional
public class UserGmailCredentialsManager {

    private final UserGmailCredentialsRepository repository;

    public UserGmailCredentialsManager(UserGmailCredentialsRepository repository) {
        this.repository = repository;
    }

    public Optional<UserGmailCredentials> findByUserId(Long userId) {
        return repository.findById(userId);
    }

    /**
     * Upserts just the client id/secret for a user (from the uploaded credentials JSON), leaving any
     * existing {@code refreshToken} untouched — re-uploading a credentials file must not silently
     * disconnect an already-connected Gmail.
     */
    public UserGmailCredentials saveClientCredentials(Long userId, String clientId, String clientSecret) {
        UserGmailCredentials row = repository.findById(userId).orElseGet(() -> new UserGmailCredentials(userId));
        row.setClientId(clientId);
        row.setClientSecret(clientSecret);
        row.setUpdatedAt(LocalDateTime.now());
        return repository.save(row);
    }

    /** Upserts the refresh token after a successful consent round-trip, leaving client id/secret intact. */
    public UserGmailCredentials saveRefreshToken(Long userId, String refreshToken) {
        UserGmailCredentials row = repository.findById(userId).orElseGet(() -> new UserGmailCredentials(userId));
        row.setRefreshToken(refreshToken);
        row.setUpdatedAt(LocalDateTime.now());
        return repository.save(row);
    }

    /**
     * Clears the refresh token (the "Disconnect" action) but keeps the client id/secret, so the user
     * can reconnect later without re-uploading the credentials file. A no-op if the user has no row.
     */
    public void clearRefreshToken(Long userId) {
        repository.findById(userId).ifPresent(row -> {
            row.setRefreshToken(null);
            row.setUpdatedAt(LocalDateTime.now());
            repository.save(row);
        });
    }

    /** {@code true} when both client id and secret are present (credentials JSON has been uploaded). */
    public boolean hasClientCredentials(Long userId) {
        return repository.findById(userId)
                .map(r -> isNotBlank(r.getClientId()) && isNotBlank(r.getClientSecret()))
                .orElse(false);
    }

    /** {@code true} when a non-blank refresh token is stored (Gmail is connected). */
    public boolean hasRefreshToken(Long userId) {
        return repository.findById(userId)
                .map(r -> isNotBlank(r.getRefreshToken()))
                .orElse(false);
    }

    private static boolean isNotBlank(String s) {
        return s != null && !s.isBlank();
    }
}

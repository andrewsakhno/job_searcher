package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * One user's Google OAuth "installed app" client credentials plus the durable refresh token for the
 * read-only Gmail connect flow — replacing the old disk-file approach ({@code GmailCredentialsConfig},
 * deleted) with real per-user DB storage.
 *
 * <p>This is a strict 1:1 with {@link User}: the owning {@code userId} (a {@code Long} matching
 * {@link User#getId()}'s auto-increment PK type) <em>is</em> the primary key (no separate surrogate id —
 * there is at most one credentials row per user), so lookups/upserts are by user id. Every field except
 * {@code userId} is nullable: a user may have uploaded the client
 * credentials JSON (populating {@code clientId}/{@code clientSecret}) but not yet completed the consent
 * round-trip, so {@code refreshToken} stays null until {@code exchangeCodeForTokens} succeeds. The
 * uploaded credentials file's raw bytes are never stored — only the two extracted string fields land
 * here. Google's fixed {@code auth_uri}/{@code token_uri} endpoints are <em>not</em> stored (they are
 * identical for every OAuth client — {@code GmailOAuthService} holds them as code constants). The
 * {@code user_gmail_credentials} table is auto-created by Hibernate {@code ddl-auto: update}.
 */
@Entity
@Table(name = "user_gmail_credentials")
public class UserGmailCredentials {

    /** Owning user id — both the primary key and the (logical) FK to {@code users.id}. */
    @Id
    @Column(name = "user_id")
    private Long userId;

    @Column(name = "client_id", columnDefinition = "TEXT")
    private String clientId;

    @Column(name = "client_secret", columnDefinition = "TEXT")
    private String clientSecret;

    @Column(name = "refresh_token", columnDefinition = "TEXT")
    private String refreshToken;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    public UserGmailCredentials() {}

    public UserGmailCredentials(Long userId) {
        this.userId = userId;
    }

    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }

    public String getClientId() { return clientId; }
    public void setClientId(String clientId) { this.clientId = clientId; }

    public String getClientSecret() { return clientSecret; }
    public void setClientSecret(String clientSecret) { this.clientSecret = clientSecret; }

    public String getRefreshToken() { return refreshToken; }
    public void setRefreshToken(String refreshToken) { this.refreshToken = refreshToken; }

    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}

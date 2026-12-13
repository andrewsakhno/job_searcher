package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * One user's Gmail login for IMAP (read) and SMTP (send): the account address plus a Google
 * <em>app password</em> (requires 2-Step Verification on the account). Strict 1:1 with {@link User}: the
 * owning {@code userId} is the primary key.
 *
 * <p>New columns are nullable on purpose: with {@code ddl-auto=update} a NOT NULL column on a non-empty table
 * is silently never added. The legacy OAuth columns ({@code client_id}, {@code client_secret},
 * {@code refresh_token}) are no longer mapped and simply stay unused in the table.
 */
@Entity
@Table(name = "user_gmail_credentials")
public class UserGmailCredentials {

    @Id
    @Column(name = "user_id")
    private Long userId;

    @Column(name = "email", columnDefinition = "TEXT")
    private String email;

    @Column(name = "app_password", columnDefinition = "TEXT")
    private String appPassword;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    public UserGmailCredentials() {}

    public UserGmailCredentials(Long userId) {
        this.userId = userId;
    }

    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }

    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }

    public String getAppPassword() { return appPassword; }
    public void setAppPassword(String appPassword) { this.appPassword = appPassword; }

    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }

    /** True when both the address and the app password are present. */
    public boolean isComplete() {
        return email != null && !email.isBlank() && appPassword != null && !appPassword.isBlank();
    }
}

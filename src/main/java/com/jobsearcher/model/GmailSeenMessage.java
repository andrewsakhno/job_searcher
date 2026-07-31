package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * One Gmail message id already examined by a manual "Проверить почту" scan for a given user — the
 * skip-list that keeps {@link com.jobsearcher.service.ApplicationEmailMatchService#checkForNewMatches()}
 * from re-fetching and re-testing the same mailbox on every click.
 *
 * <p>Before this table the scan re-listed every message since the earliest applied-vacancy date and
 * re-fetched+re-tested <em>all</em> of them on each run, forever — only actual matches were ever recorded
 * (in {@link JobApplicationEmailMatch}), so a message that matched nothing was fetched again and again
 * indefinitely. Recording every <em>seen</em> id here lets the scan skip the expensive per-message Gmail
 * {@code format=full} fetch entirely for anything examined before, matched or not.
 *
 * <p>The link to the user is a plain {@code userId} {@code Long} column (FK-by-convention to
 * {@link User#getId()}), <em>not</em> a JPA relation — mirroring how {@link JobApplicationEmailMatch}
 * references {@link JobPosting} by a plain column. There is no DB-level unique constraint on
 * {@code (userId, gmailMessageId)}; duplicate insertion is prevented in the service layer with a
 * check-before-insert ({@code existsByUserIdAndGmailMessageId}), matching the {@link JobApplicationEmailMatch}
 * precedent exactly. The {@code gmail_seen_messages} table is auto-created by Hibernate {@code ddl-auto: update}.
 */
@Entity
@Table(name = "gmail_seen_messages")
public class GmailSeenMessage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** FK-by-convention to {@link User#getId()} (plain Long column, not a JPA relation). */
    @Column(name = "user_id", nullable = false)
    private Long userId;

    /** Gmail's own immutable message id, used together with {@link #userId} for the seen check. */
    @Column(name = "gmail_message_id", nullable = false)
    private String gmailMessageId;

    /** When this message was first examined by a scan. */
    @Column(name = "seen_at")
    private LocalDateTime seenAt;

    public GmailSeenMessage() {}

    public GmailSeenMessage(Long userId, String gmailMessageId) {
        this.userId = userId;
        this.gmailMessageId = gmailMessageId;
        this.seenAt = LocalDateTime.now();
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }

    public String getGmailMessageId() { return gmailMessageId; }
    public void setGmailMessageId(String gmailMessageId) { this.gmailMessageId = gmailMessageId; }

    public LocalDateTime getSeenAt() { return seenAt; }
    public void setSeenAt(LocalDateTime seenAt) { this.seenAt = seenAt; }
}

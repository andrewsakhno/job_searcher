package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * One Gmail message examined by a manual "Проверить почту" scan for a given user — matched to an applied
 * vacancy or not. This is the backing store for the "Вся почта" tab on {@code /applications}: it captures
 * <em>every</em> message the scan looks at, not just the ones that link to a vacancy (those go, as before,
 * to {@link JobApplicationEmailMatch}).
 *
 * <p>Rows are inserted as a side effect of
 * {@link com.jobsearcher.service.ApplicationEmailMatchService#checkForNewMatches()}'s existing per-message
 * scan loop — there is no separate Gmail API call; the message is already fetched+parsed for the
 * vacancy-matching heuristic, and we simply persist it here too.
 *
 * <p>The link to the user is a plain {@code userId} {@code Long} column (FK-by-convention to
 * {@link User#getId()}), <em>not</em> a JPA relation — mirroring {@link GmailSeenMessage#getUserId()}.
 * No dedup constraint is needed: a given Gmail message id is only ever examined once per user (the
 * {@link GmailSeenMessage} seen-list already guarantees the {@code format=full} fetch happens at most once),
 * so every insert here is naturally unique — a plain {@code save()}, with no check-before-insert. The
 * {@code gmail_inbox_messages} table is auto-created by Hibernate {@code ddl-auto: update}.
 */
@Entity
@Table(name = "gmail_inbox_messages")
public class GmailInboxMessage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** FK-by-convention to {@link User#getId()} (plain Long column, not a JPA relation). */
    @Column(name = "user_id", nullable = false)
    private Long userId;

    /** Gmail's own immutable message id. */
    @Column(name = "gmail_message_id")
    private String gmailMessageId;

    /** Bare sender email address (e.g. {@code recruiter@acme.io}). */
    @Column(name = "sender_email")
    private String senderEmail;

    /** The sender's email domain (everything after {@code @}). */
    @Column(name = "sender_domain")
    private String senderDomain;

    /** The message subject header. */
    @Column(columnDefinition = "TEXT")
    private String subject;

    /** Gmail's short preview snippet. */
    @Column(columnDefinition = "TEXT")
    private String snippet;

    /** Extracted plain-text body; null when MIME body extraction failed (UI falls back to the snippet). */
    @Column(columnDefinition = "TEXT")
    private String bodyText;

    /** When the message was received (account/server timezone). */
    @Column(name = "received_at")
    private LocalDateTime receivedAt;

    /** When this row was written by the scan. */
    @Column(name = "created_at")
    private LocalDateTime createdAt;

    /**
     * {@code PENDING}/{@code FETCHED}/{@code FAILED} — whether {@link #bodyText} has been fetched yet.
     * Rows written by {@link com.jobsearcher.service.ApplicationEmailMatchService#checkForNewMatches()}
     * already carry the full body at insert time and are stamped {@code FETCHED} immediately; rows
     * written by the lightweight {@link com.jobsearcher.service.GmailInboxSyncService} metadata-only
     * refresh start as {@code PENDING} and are filled in on demand by {@link
     * com.jobsearcher.service.GmailContentFetchQueue}. Null on rows predating this column — treated as
     * {@code FETCHED} (they already have whatever body they're ever going to have).
     */
    @Column(name = "content_status")
    private String contentStatus;

    public GmailInboxMessage() {}

    public GmailInboxMessage(Long userId, String gmailMessageId, String senderEmail, String senderDomain,
                             String subject, String snippet, String bodyText, LocalDateTime receivedAt) {
        this(userId, gmailMessageId, senderEmail, senderDomain, subject, snippet, bodyText, receivedAt, FETCHED);
    }

    public GmailInboxMessage(Long userId, String gmailMessageId, String senderEmail, String senderDomain,
                             String subject, String snippet, String bodyText, LocalDateTime receivedAt,
                             String contentStatus) {
        this.userId = userId;
        this.gmailMessageId = gmailMessageId;
        this.senderEmail = senderEmail;
        this.senderDomain = senderDomain;
        this.subject = subject;
        this.snippet = snippet;
        this.bodyText = bodyText;
        this.receivedAt = receivedAt;
        this.createdAt = LocalDateTime.now();
        this.contentStatus = contentStatus;
    }

    public static final String PENDING = "PENDING";
    public static final String FETCHED = "FETCHED";
    public static final String FAILED = "FAILED";
    public static final String QUEUED = "QUEUED";
    public static final String REQUESTED = "REQUESTED";

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }

    public String getGmailMessageId() { return gmailMessageId; }
    public void setGmailMessageId(String gmailMessageId) { this.gmailMessageId = gmailMessageId; }

    public String getSenderEmail() { return senderEmail; }
    public void setSenderEmail(String senderEmail) { this.senderEmail = senderEmail; }

    public String getSenderDomain() { return senderDomain; }
    public void setSenderDomain(String senderDomain) { this.senderDomain = senderDomain; }

    public String getSubject() { return subject; }
    public void setSubject(String subject) { this.subject = subject; }

    public String getSnippet() { return snippet; }
    public void setSnippet(String snippet) { this.snippet = snippet; }

    public String getBodyText() { return bodyText; }
    public void setBodyText(String bodyText) { this.bodyText = bodyText; }

    public LocalDateTime getReceivedAt() { return receivedAt; }
    public void setReceivedAt(LocalDateTime receivedAt) { this.receivedAt = receivedAt; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public String getContentStatus() { return contentStatus; }
    public void setContentStatus(String contentStatus) { this.contentStatus = contentStatus; }
}

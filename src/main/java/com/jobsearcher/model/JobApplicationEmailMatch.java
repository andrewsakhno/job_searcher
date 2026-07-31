package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * One Gmail message matched (by sender domain / display name vs. company name — see
 * {@link com.jobsearcher.service.ApplicationEmailMatchService}) to a vacancy the user has applied to
 * ({@link JobPosting#getAppliedAt()} not null). Backs the {@code /applications} page's per-vacancy
 * status badge and its "history" modal.
 *
 * <p>The link to the vacancy is a plain {@code jobId} String column (FK-by-convention to
 * {@link JobPosting#getJobId()}), <em>not</em> a JPA {@code @ManyToOne} relation — mirroring how
 * {@link GeneratedCv#getJobId()} / {@link Note} reference a vacancy in this codebase. There is no
 * DB-level unique constraint on {@code (jobId, gmailMessageId)}; duplicate insertion is prevented in
 * the service layer with a check-before-insert ({@code existsByJobIdAndGmailMessageId}), matching the
 * find-then-save convention used elsewhere (e.g. {@code GeneratedCvManager.upsert}).
 *
 * <p>The row is inserted with {@code classification == null} (pending) the moment a match is found,
 * carrying everything already known from the Gmail fetch (subject/snippet/body/sender/receivedAt); an
 * LLM classification job is then enqueued through {@code RateLimiterService} and fills in
 * {@code classification}/{@code classificationReason}/{@code classifiedAt} once it runs.
 */
@Entity
@Table(name = "job_application_email_matches")
public class JobApplicationEmailMatch {

    /** {@link #classification} values — the model must return exactly one of these. */
    public static final String INTERVIEW = "INTERVIEW";
    public static final String REJECTION = "REJECTION";
    public static final String OTHER = "OTHER";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** FK-by-convention to {@link JobPosting#getJobId()} (plain String column, not a JPA relation). */
    @Column(name = "job_id", nullable = false)
    private String jobId;

    /** Gmail's own immutable message id, used together with {@link #jobId} for the dedup check. */
    @Column(name = "gmail_message_id", nullable = false)
    private String gmailMessageId;

    @Column(name = "sender_email")
    private String senderEmail;

    @Column(name = "sender_domain")
    private String senderDomain;

    @Column(name = "subject", columnDefinition = "TEXT")
    private String subject;

    /** Gmail's own short preview text — always present, the classification fallback when {@link #bodyText} is null. */
    @Column(name = "snippet", columnDefinition = "TEXT")
    private String snippet;

    /** Extracted plain-text body when MIME parsing succeeds; null falls back to {@link #snippet} for classification. */
    @Column(name = "body_text", columnDefinition = "TEXT")
    private String bodyText;

    /** The message's Gmail internal date (epoch millis) as a local datetime. */
    @Column(name = "received_at")
    private LocalDateTime receivedAt;

    /** {@link #INTERVIEW}/{@link #REJECTION}/{@link #OTHER}; null = classification still pending/queued. */
    @Column(name = "classification")
    private String classification;

    /** One-line LLM-provided reason for the classification; null while pending. */
    @Column(name = "classification_reason", columnDefinition = "TEXT")
    private String classificationReason;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    /** When the classification landed; null while pending. */
    @Column(name = "classified_at")
    private LocalDateTime classifiedAt;

    public JobApplicationEmailMatch() {}

    public JobApplicationEmailMatch(String jobId, String gmailMessageId, String senderEmail, String senderDomain,
                                    String subject, String snippet, String bodyText, LocalDateTime receivedAt) {
        this.jobId = jobId;
        this.gmailMessageId = gmailMessageId;
        this.senderEmail = senderEmail;
        this.senderDomain = senderDomain;
        this.subject = subject;
        this.snippet = snippet;
        this.bodyText = bodyText;
        this.receivedAt = receivedAt;
        this.createdAt = LocalDateTime.now();
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getJobId() { return jobId; }
    public void setJobId(String jobId) { this.jobId = jobId; }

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

    public String getClassification() { return classification; }
    public void setClassification(String classification) { this.classification = classification; }

    public String getClassificationReason() { return classificationReason; }
    public void setClassificationReason(String classificationReason) { this.classificationReason = classificationReason; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public LocalDateTime getClassifiedAt() { return classifiedAt; }
    public void setClassifiedAt(LocalDateTime classifiedAt) { this.classifiedAt = classifiedAt; }
}

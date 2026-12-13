package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/** One email sent through the {@code email_send_message} MCP tool; the record the mobile app syncs. */
@Entity
@Table(name = "sent_emails")
public class SentEmail {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "gmail_message_id")
    private String gmailMessageId;

    @Column(name = "thread_id")
    private String threadId;

    @Column(name = "recipients", columnDefinition = "TEXT")
    private String recipients;

    @Column(columnDefinition = "TEXT")
    private String subject;

    @Column(columnDefinition = "TEXT")
    private String body;

    @Column(name = "attachment_names", columnDefinition = "TEXT")
    private String attachmentNames;

    @Column(name = "sent_at")
    private LocalDateTime sentAt;

    public SentEmail() {}

    public SentEmail(String gmailMessageId, String threadId, String recipients, String subject, String body,
                     String attachmentNames) {
        this.gmailMessageId = gmailMessageId;
        this.threadId = threadId;
        this.recipients = recipients;
        this.subject = subject;
        this.body = body;
        this.attachmentNames = attachmentNames;
        this.sentAt = LocalDateTime.now();
    }

    public Long getId() { return id; }
    public String getGmailMessageId() { return gmailMessageId; }
    public String getThreadId() { return threadId; }
    public String getRecipients() { return recipients; }
    public String getSubject() { return subject; }
    public String getBody() { return body; }
    public String getAttachmentNames() { return attachmentNames; }
    public LocalDateTime getSentAt() { return sentAt; }
}

package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.LocalDateTime;

/**
 * One message in a managed LinkedIn thread's durable transcript — the webapp-side history/monitoring
 * log behind {@link LinkedinManagedContact}, distinct from {@link LinkedinBotLog}'s per-request
 * transcript snapshots (which capture what was fed into one drafting call, not the conversation itself).
 * {@code chrome-extension/content.js#scrapeLinkedInChat} always returns the whole visible thread
 * oldest-first with no stable per-message id, so {@link #position} (0-based index within that scraped
 * list) is the append-only ordering/dedup key: {@code LinkedinChatMessageManager#appendNew} only ever
 * inserts rows at or beyond the already-stored count for a thread.
 */
@Entity
@Table(name = "linkedin_chat_messages", uniqueConstraints = @UniqueConstraint(columnNames = {"thread_id", "position"}))
public class LinkedinChatMessage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "thread_id", nullable = false)
    private String threadId;

    @Column(name = "position", nullable = false)
    private int position;

    @Column(name = "sender", nullable = false)
    private String sender;

    @Column(name = "text", nullable = false, columnDefinition = "TEXT")
    private String text;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    /**
     * {@link LinkedinMessageStatus#DRAFT} only for a "me" row inserted the instant the model's reply is
     * ready ({@code LinkedinChatMessageManager#createDraft}, mirrors the {@link LinkedinReadyDraft} row
     * named by {@link #readyDraftId}); every other row (scraped "them"/"me" history, and any draft row
     * once actually sent — see {@code LinkedinChatMessageManager#markSent}/{@code #appendNew}) is
     * {@link LinkedinMessageStatus#SEND}.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private LinkedinMessageStatus status = LinkedinMessageStatus.SEND;

    /** Set only on a {@link LinkedinMessageStatus#DRAFT} row — the {@link LinkedinReadyDraft} it mirrors, so {@code markSent} can find it directly instead of waiting for the next scrape. */
    @Column(name = "ready_draft_id")
    private Long readyDraftId;

    /**
     * POC: filled asynchronously by {@code LinkedinCvIntentClassifierService} shortly after this row is
     * inserted (fire-and-forget from {@code ExtensionApiController#appendLinkedinChatHistory}, "them"
     * messages only) — null until classified, never recomputed once set. Whether the contact appears to
     * be asking the candidate to send/share their CV.
     */
    @Column(name = "cv_requested")
    private Boolean cvRequested;

    /**
     * Set alongside {@link #cvRequested} when true — the job description text the classifier located
     * anywhere in the transcript up to and including this message (may be a different message than this
     * one, or absent even when {@link #cvRequested} is true).
     */
    @Column(name = "job_description_extract", columnDefinition = "TEXT")
    private String jobDescriptionExtract;

    protected LinkedinChatMessage() {}

    public LinkedinChatMessage(String threadId, int position, String sender, String text) {
        this.threadId = threadId;
        this.position = position;
        this.sender = sender;
        this.text = text;
        this.createdAt = LocalDateTime.now();
    }

    /** See {@link #status}/{@link #readyDraftId} — {@code position} is the slot this message will occupy once the extension's next scrape confirms it was actually sent (see {@code LinkedinChatMessageManager#appendNew}). */
    public static LinkedinChatMessage draft(String threadId, int position, String text, Long readyDraftId) {
        LinkedinChatMessage message = new LinkedinChatMessage(threadId, position, "me", text);
        message.status = LinkedinMessageStatus.DRAFT;
        message.readyDraftId = readyDraftId;
        return message;
    }

    /** The extension confirmed it actually clicked Send — see {@code LinkedinChatMessageManager#markSent}. No-op if already promoted (e.g. by {@code #confirmSent} on the next scrape beating this call). */
    public void markSent() {
        this.status = LinkedinMessageStatus.SEND;
    }

    /** The next scrape found real content at this row's position — see {@code LinkedinChatMessageManager#appendNew}. Reconciles the scraped text (the candidate may have edited it before sending) and promotes {@link #status}. */
    public void confirmSent(String scrapedText) {
        this.text = scrapedText;
        this.status = LinkedinMessageStatus.SEND;
    }

    public Long getId() { return id; }

    public String getThreadId() { return threadId; }

    public int getPosition() { return position; }

    public String getSender() { return sender; }

    public String getText() { return text; }

    public LocalDateTime getCreatedAt() { return createdAt; }

    public Boolean getCvRequested() { return cvRequested; }

    public String getJobDescriptionExtract() { return jobDescriptionExtract; }

    public LinkedinMessageStatus getStatus() { return status; }

    public Long getReadyDraftId() { return readyDraftId; }

    public void setCvIntentClassification(boolean cvRequested, String jobDescriptionExtract) {
        this.cvRequested = cvRequested;
        this.jobDescriptionExtract = jobDescriptionExtract;
    }
}

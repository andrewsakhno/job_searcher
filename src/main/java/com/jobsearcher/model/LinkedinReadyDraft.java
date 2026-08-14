package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * A LinkedIn chat reply {@link com.jobsearcher.service.LinkedinChatReplyService} has drafted and
 * the extension has inserted into the compose box, but nobody has clicked Send yet — created the
 * moment the LLM call finishes (see {@code LinkedinChatReplyService#runGenerate}), which is the
 * server-observable point matching "the model answered". Backend is the source of truth for this
 * state (not {@code chrome-extension/background.js}'s {@code linkedinReadyDrafts} in-memory list,
 * which only mirrors it locally for the side panel), so the Android app can also see it via a
 * normal sync and act on it: {@link #approvedForSend} is set remotely (webapp or Android) and
 * polled by the extension (only the extension can actually click LinkedIn's Send button in the
 * browser), which then flips {@link #sent} once it has. Not-yet-sent rows are resent in full on
 * every Android sync (small volume, no delta/ack bookkeeping needed — same idiom as {@code
 * SyncResponse#emailMatches}), so there is no {@code android_synced_at} column here.
 */
@Entity
@Table(name = "linkedin_ready_drafts")
public class LinkedinReadyDraft {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** LinkedIn's own thread id, parsed by the extension from the conversation URL — how the extension re-finds/re-opens the right tab/conversation to actually click Send. */
    @Column(name = "thread_id")
    private String threadId;

    @Column(name = "thread_url", columnDefinition = "TEXT")
    private String threadUrl;

    /** Best-effort scraped conversation partner name, may be null. */
    @Column(name = "contact_name")
    private String contactName;

    /** "Focused" / "Message requests" — which LinkedIn inbox folder the conversation was found in (Auto-Check only; null for the manual/current-user paths). */
    @Column(name = "folder")
    private String folder;

    @Column(name = "reply_text", nullable = false, columnDefinition = "TEXT")
    private String replyText;

    @Column(name = "confident", nullable = false)
    private boolean confident;

    @Column(name = "inserted_at", nullable = false)
    private LocalDateTime insertedAt;

    /** Set true by the webapp or Android's Notification tab ("Send" tap) — the candidate's own instruction to send now, whatever the extension's own auto-send timeout is doing. */
    @Column(name = "approved_for_send", nullable = false)
    private boolean approvedForSend;

    /** The candidate's edited text, if they changed it before approving — the extension sends this instead of {@link #replyText} when present. */
    @Column(name = "approved_text", columnDefinition = "TEXT")
    private String approvedText;

    @Column(name = "approved_at")
    private LocalDateTime approvedAt;

    @Column(name = "sent", nullable = false)
    private boolean sent;

    @Column(name = "sent_at")
    private LocalDateTime sentAt;

    protected LinkedinReadyDraft() {}

    public LinkedinReadyDraft(String threadId, String threadUrl, String contactName, String folder,
                               String replyText, boolean confident) {
        this.threadId = threadId;
        this.threadUrl = threadUrl;
        this.contactName = contactName;
        this.folder = folder;
        this.replyText = replyText;
        this.confident = confident;
        this.insertedAt = LocalDateTime.now();
    }

    public Long getId() { return id; }

    public String getThreadId() { return threadId; }

    public String getThreadUrl() { return threadUrl; }

    public String getContactName() { return contactName; }

    public String getFolder() { return folder; }

    public String getReplyText() { return replyText; }

    public boolean isConfident() { return confident; }

    public LocalDateTime getInsertedAt() { return insertedAt; }

    public boolean isApprovedForSend() { return approvedForSend; }
    public void setApprovedForSend(boolean approvedForSend) { this.approvedForSend = approvedForSend; }

    public String getApprovedText() { return approvedText; }
    public void setApprovedText(String approvedText) { this.approvedText = approvedText; }

    public LocalDateTime getApprovedAt() { return approvedAt; }
    public void setApprovedAt(LocalDateTime approvedAt) { this.approvedAt = approvedAt; }

    public boolean isSent() { return sent; }
    public void setSent(boolean sent) { this.sent = sent; }

    public LocalDateTime getSentAt() { return sentAt; }
    public void setSentAt(LocalDateTime sentAt) { this.sentAt = sentAt; }

    /** Text to actually send: the candidate's edit if they made one, otherwise the model's original draft. */
    public String textToSend() {
        return (approvedText != null && !approvedText.isBlank()) ? approvedText : replyText;
    }
}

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

    /** Set true by the webapp or Android's LinkedIn Notifications tab ("Send" tap) — the candidate's own instruction to send now, whatever the extension's own auto-send timeout is doing. */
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

    /** Swiped away on Android's merged LinkedIn Notifications tab — hides it from that history mirror going forward without touching the actual send workflow above. */
    @Column(name = "dismissed", nullable = false)
    private boolean dismissed;

    @Column(name = "dismissed_at")
    private LocalDateTime dismissedAt;

    /**
     * Set from the webapp's Profile page "Recent activity" chat view (or Android's LinkedIn
     * Notifications tab) — the candidate's own instruction that this draft must never actually go
     * out, whatever else happens to it. {@link com.jobsearcher.repository.LinkedinReadyDraftRepository#findByApprovedForSendTrueAndSentFalseAndCancelledFalse}
     * excludes a cancelled row from the extension's approve/send poll, and {@code background.js}'s
     * {@code processLinkedinAutoSend} separately checks {@link com.jobsearcher.manager.LinkedinReadyDraftManager#findCancelledIds()}
     * on every tick to catch a draft it already auto-inserted before the candidate cancelled it.
     * Does not affect {@link #sent} rows — cancelling something already sent would be a lie.
     */
    @Column(name = "cancelled", nullable = false, columnDefinition = "boolean default false")
    private boolean cancelled;

    @Column(name = "cancelled_at")
    private LocalDateTime cancelledAt;

    /**
     * True while this row is a question awaiting the candidate's own input, not yet a sendable
     * draft — created by {@link com.jobsearcher.service.LinkedinChatReplyService} when a request with
     * no live side panel watching for this specific result (the Chrome extension's Auto-Check inbox
     * scan, or a background watch like managed-contact/current-user continuation firing off a merely
     * open/focused tab — see {@code LinkedinChatReplyService#enqueue}'s {@code liveAnswerBox} param)
     * comes back {@code confident=false}.
     * {@link #replyText} is blank and unused while this is true; {@link #interpretation} is what the
     * Android LinkedIn Notifications tab shows instead, with a free-text answer box in place of the
     * normal edit-the-draft box. Once the candidate answers ({@code .../ready-drafts/{id}/answer}),
     * this same row is updated in place (not replaced) to {@code needsAnswer=false},
     * {@code confident=true}, and a real {@link #replyText} — "changes shape" exactly like every other
     * row-state transition here, it just starts from a question instead of straight from a draft.
     */
    @Column(name = "needs_answer", nullable = false)
    private boolean needsAnswer;

    /** Set only alongside {@link #needsAnswer}: the model's one-sentence, plain-language summary of what's actually being asked, so the candidate can answer without re-reading the whole conversation. */
    @Column(name = "interpretation", columnDefinition = "TEXT")
    private String interpretation;

    /**
     * The scraped conversation transcript (same shape {@code LinkedinChatReplyService} was originally
     * given), stashed only for a {@link #needsAnswer} row — re-drafting once the candidate answers
     * happens entirely server-side (Android has no access to the LinkedIn page to re-scrape), so the
     * transcript has to be durable here rather than re-fetched.
     */
    @Column(name = "messages_json", columnDefinition = "TEXT")
    private String messagesJson;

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

    /** Factory for a {@link #needsAnswer} row — see that field's Javadoc. {@code replyText} starts blank; {@link #confident} starts false since nothing sendable exists yet. */
    public static LinkedinReadyDraft question(String threadId, String threadUrl, String contactName, String folder,
                                               String interpretation, String messagesJson) {
        LinkedinReadyDraft draft = new LinkedinReadyDraft(threadId, threadUrl, contactName, folder, "", false);
        draft.needsAnswer = true;
        draft.interpretation = interpretation;
        draft.messagesJson = messagesJson;
        return draft;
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

    public boolean isDismissed() { return dismissed; }
    public void setDismissed(boolean dismissed) { this.dismissed = dismissed; }

    public LocalDateTime getDismissedAt() { return dismissedAt; }
    public void setDismissedAt(LocalDateTime dismissedAt) { this.dismissedAt = dismissedAt; }

    public boolean isCancelled() { return cancelled; }
    public LocalDateTime getCancelledAt() { return cancelledAt; }

    /** Toggled from the webapp/Android — see {@link #cancelled}'s Javadoc. A no-op (never lies about {@link #sent}) if this draft already went out. */
    public void setCancelled(boolean cancelled) {
        if (this.sent) return;
        this.cancelled = cancelled;
        this.cancelledAt = cancelled ? LocalDateTime.now() : null;
    }

    public boolean isNeedsAnswer() { return needsAnswer; }

    public String getInterpretation() { return interpretation; }

    public String getMessagesJson() { return messagesJson; }

    /** Text to actually send: the candidate's edit if they made one, otherwise the model's original draft. */
    public String textToSend() {
        return (approvedText != null && !approvedText.isBlank()) ? approvedText : replyText;
    }

    /** The candidate answered a {@link #needsAnswer} question — the model's own rephrased reply resolves this same row in place, "changing shape" from a question to a normal ready-to-send draft rather than leaving a stale question row behind a brand-new one. */
    public void resolveQuestion(String replyText) {
        this.replyText = replyText;
        this.confident = true;
        this.needsAnswer = false;
        this.interpretation = null;
        this.insertedAt = LocalDateTime.now();
    }
}

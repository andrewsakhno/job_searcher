package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * One LinkedIn contact the candidate has started chatting with via the extension's "Start" button —
 * added once (first click) and never removed, so from then on {@link com.jobsearcher.service.LinkedinChatReplyService}
 * keeps drafting/auto-sending replies for this thread without the candidate needing to click Start
 * again (chrome-extension's {@code checkManagedContinuation}). {@link #inService} is a presence
 * heartbeat — {@code chrome-extension/background.js} tracks the focused browser window/tab and posts
 * whenever it enters/leaves this exact thread — which doubles as the webapp-side history/monitoring
 * surface for which conversations the bot is actively watching right now. {@link #lastMessageAt} is the
 * clock behind {@link com.jobsearcher.manager.LinkedinManagedContactManager#isManaged}'s staleness gate:
 * once it's more than {@code linkedin_managed_stale_hours} in the past, auto-continuation stops and the
 * Start button reappears for this thread, even though the row itself is never removed.
 */
@Entity
@Table(name = "linkedin_managed_contacts")
public class LinkedinManagedContact {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "thread_id", nullable = false, unique = true)
    private String threadId;

    @Column(name = "thread_url", columnDefinition = "TEXT")
    private String threadUrl;

    @Column(name = "contact_name")
    private String contactName;

    @Column(name = "in_service", nullable = false)
    private boolean inService;

    @Column(name = "last_seen_at")
    private LocalDateTime lastSeenAt;

    /** Bumped to "now" on every Start click and every genuinely new message appended to this thread's {@link com.jobsearcher.model.LinkedinChatMessage} history — see the class javadoc. */
    @Column(name = "last_message_at")
    private LocalDateTime lastMessageAt;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    /**
     * Candidate-editable LLM-generated gist of this thread's transcript so far, produced on demand from
     * the Profile page's "Recent activity" pill ({@code LinkedinContactSummaryService}) — null until the
     * candidate first requests one. Overwritten wholesale on regeneration or a manual edit; no history kept.
     */
    @Column(name = "summary_text", columnDefinition = "TEXT")
    private String summaryText;

    /**
     * Bumped to "now" whenever an external MCP client (see {@code com.jobsearcher.mcp.ExtensionMcpConfig}'s
     * {@code chat_read_conversation}/{@code chat_send_message} tools) reads or sends into this thread —
     * auto-detected, not an explicit toggle. {@link com.jobsearcher.manager.LinkedinManagedContactManager#isExternal}
     * gates on this being within a short staleness window, same TTL-flag shape as {@link #lastMessageAt}/
     * {@code isManaged}, so external control lapses on its own (chrome-extension's local auto-draft/auto-send
     * mechanisms resume) once the external client stops touching this thread, rather than needing an explicit
     * "release" call.
     */
    @Column(name = "external_control_at")
    private LocalDateTime externalControlAt;

    protected LinkedinManagedContact() {}

    public LinkedinManagedContact(String threadId, String threadUrl, String contactName) {
        this.threadId = threadId;
        this.threadUrl = threadUrl;
        this.contactName = contactName;
        this.createdAt = LocalDateTime.now();
        this.lastMessageAt = this.createdAt;
    }

    public Long getId() { return id; }

    public String getThreadId() { return threadId; }

    public String getThreadUrl() { return threadUrl; }
    public void setThreadUrl(String threadUrl) { this.threadUrl = threadUrl; }

    public String getContactName() { return contactName; }
    public void setContactName(String contactName) { this.contactName = contactName; }

    public boolean isInService() { return inService; }
    public void setInService(boolean inService) { this.inService = inService; }

    public LocalDateTime getLastSeenAt() { return lastSeenAt; }
    public void setLastSeenAt(LocalDateTime lastSeenAt) { this.lastSeenAt = lastSeenAt; }

    public LocalDateTime getLastMessageAt() { return lastMessageAt; }
    public void setLastMessageAt(LocalDateTime lastMessageAt) { this.lastMessageAt = lastMessageAt; }

    public LocalDateTime getCreatedAt() { return createdAt; }

    public String getSummaryText() { return summaryText; }
    public void setSummaryText(String summaryText) { this.summaryText = summaryText; }

    public LocalDateTime getExternalControlAt() { return externalControlAt; }
    public void setExternalControlAt(LocalDateTime externalControlAt) { this.externalControlAt = externalControlAt; }
}

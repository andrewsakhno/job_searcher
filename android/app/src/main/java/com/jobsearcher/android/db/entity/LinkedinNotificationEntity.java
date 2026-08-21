package com.jobsearcher.android.db.entity;

import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

/**
 * One LinkedIn assistant message ever drafted (confident=true only), mirrored from the webapp's
 * {@code linkedin_ready_drafts} table — full history snapshot on every sync, newest first
 * (deleteAll+insertAll, see {@code SyncManager#applyLinkedinNotifications}). Backs the single
 * merged "LinkedIn Notifications" tab: a row still awaiting {@link #approvedForSend}/{@link #sent}
 * renders with Send/edit controls ({@code LinkedinNotificationAdapter}'s actionable view type), any
 * other row (approved, sent, or low-confidence) renders as a read-only pill. {@link #pendingDismiss}
 * is the one locally-owned field — set by a swipe on a pill row, pushed up on the next sync
 * ({@code SyncRequest#linkedinNotificationDismissals}), and never round-tripped back down: once the
 * webapp excludes the row going forward, this table's next full replace simply stops including it.
 */
@Entity(tableName = "linkedin_notifications")
public class LinkedinNotificationEntity {

    @PrimaryKey
    public long id;

    @ColumnInfo(name = "thread_id")
    public String threadId;

    @ColumnInfo(name = "thread_url")
    public String threadUrl;

    @ColumnInfo(name = "contact_name")
    public String contactName;

    public String folder;

    @ColumnInfo(name = "reply_text")
    public String replyText;

    public boolean confident;

    @ColumnInfo(name = "inserted_at")
    public String insertedAt;

    @ColumnInfo(name = "approved_for_send")
    public boolean approvedForSend;

    public boolean sent;

    @ColumnInfo(name = "sent_at")
    public String sentAt;

    /** Set locally by a swipe on a pill row; read by the next sync's push, never written from a server response. */
    @ColumnInfo(name = "pending_dismiss")
    public boolean pendingDismiss;

    /** True for a question awaiting the candidate's own answer (see the backend's {@code LinkedinReadyDraft#isNeedsAnswer}), rather than a drafted reply — {@link LinkedinNotificationAdapter} renders a third row shape for it: contact + {@link #interpretation} + a free-text answer box, instead of the actionable edit-the-draft box or the read-only pill. {@link #replyText} is blank/unused while this is true. */
    public boolean needsAnswer;

    /** Set only alongside {@link #needsAnswer}: the model's plain-language summary of what's being asked. */
    public String interpretation;

    /** Mirrors the backend's {@code LinkedinReadyDraft#isCancelled} — the candidate's "don't send this" instruction, set from here or the webapp's Recent-activity chat view. {@link LinkedinNotificationAdapter#isActionable} excludes a cancelled row (it renders as a read-only pill instead), since the extension will never send it regardless of {@link #approvedForSend}. */
    public boolean cancelled;
}

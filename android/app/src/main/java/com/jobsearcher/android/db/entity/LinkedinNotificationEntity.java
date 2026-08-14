package com.jobsearcher.android.db.entity;

import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

/**
 * One LinkedIn assistant message ever drafted (confident=true only), mirrored from the webapp's
 * {@code linkedin_ready_drafts} table — full history snapshot on every sync, newest first, unlike
 * {@link LinkedinReadyDraftEntity}'s pending-only mirror which drops a row the moment it's sent.
 * Backs the read-only "LinkedIn Notifications" tab.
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
}

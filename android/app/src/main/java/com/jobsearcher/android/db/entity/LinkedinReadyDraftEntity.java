package com.jobsearcher.android.db.entity;

import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

/**
 * A LinkedIn reply the model has drafted but nobody has sent yet — mirrored from the webapp's
 * {@code linkedin_ready_drafts} table (see backend's {@code LinkedinReadyDraft}), full snapshot on
 * every sync like {@link EmailMatchEntity} (no delta/ack bookkeeping: a sent draft simply stops
 * being included in the next sync response and is deleted locally, see SyncManager.applyResponse).
 * Backs the Notification tab, opened either from the sync-driven list here or directly from an FCM
 * push tap (FcmService) carrying the same {@code id}.
 */
@Entity(tableName = "linkedin_ready_drafts")
public class LinkedinReadyDraftEntity {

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
}

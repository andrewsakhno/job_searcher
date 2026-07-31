package com.jobsearcher.android.db.entity;

import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

/**
 * One Gmail-reply match for an applied vacancy, mirrored from the webapp's
 * {@code job_application_email_matches} table. Webapp-authoritative: the {@code id} is the
 * webapp's own match id (Android never generates its own), and the whole table is replaced
 * on every sync (see SyncManager.applyResponse).
 */
@Entity(tableName = "email_matches")
public class EmailMatchEntity {

    @PrimaryKey
    public long id;

    @ColumnInfo(name = "job_id")
    public String jobId;

    @ColumnInfo(name = "gmail_message_id")
    public String gmailMessageId;

    @ColumnInfo(name = "sender_email")
    public String senderEmail;

    @ColumnInfo(name = "sender_domain")
    public String senderDomain;

    public String subject;
    public String snippet;

    /** "INTERVIEW" | "REJECTION" | "OTHER" | null. */
    public String classification;

    @ColumnInfo(name = "classification_reason")
    public String classificationReason;

    @ColumnInfo(name = "received_at")
    public String receivedAt;
}

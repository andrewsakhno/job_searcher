package com.jobsearcher.android.db.entity;

import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

/**
 * One "add a skill gap" submission from the CV-match Differences pills, queued locally until the
 * next successful sync pushes it to the webapp (see {@code SyncManager}) as a
 * {@code POST /api/knowledge-bank/interview}-equivalent. The webapp then files it as a fresh
 * {@code DRAFT} knowledge-bank row, which flows back down on a later sync into
 * {@link KnowledgeBankEntryEntity} and shows up in the AI Assistant tab like any other draft.
 */
@Entity(tableName = "pending_kb_interviews")
public class PendingKbInterviewEntity {

    @PrimaryKey(autoGenerate = true)
    public long id;

    @ColumnInfo(name = "job_id")
    public String jobId;

    public String skill;
    public String project;

    public String description;
}

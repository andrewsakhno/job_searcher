package com.jobsearcher.android.db.entity;

import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

/**
 * One knowledge-bank draft entry mirrored from the webapp for the AI Assistant tab.
 * Webapp-authoritative for {@code id}/{@code project}/{@code skill}/{@code description}/
 * {@code jobId}/{@code vacancyText}; the dialogue itself (transcript, resolution) runs entirely
 * on-device against Gemini (see {@code GeminiDialogueEngine}), then {@link #pendingResolution}
 * carries the outcome back to the webapp on the next sync — same monotonic, first-write-wins
 * idiom as {@code VacancyEntity}'s pending apply/dismiss fields (once resolved locally, never
 * reversed).
 */
@Entity(tableName = "knowledge_bank_entries")
public class KnowledgeBankEntryEntity {

    /** The webapp's own {@code knowledge_bank_entries.id} — Android never generates its own. */
    @PrimaryKey
    public long id;

    public String project;
    public String skill;
    public String description;

    @ColumnInfo(name = "job_id")
    public String jobId;

    @ColumnInfo(name = "vacancy_text")
    public String vacancyText;

    /** Accumulating {@code [{"role":..,"text":..}]} JSON, same shape as the webapp's column — built turn-by-turn on-device since the engine is stateless per call. */
    @ColumnInfo(name = "dialogue_transcript")
    public String dialogueTranscript;

    /**
     * {@code "DRAFT"}/{@code "IN_PROGRESS"}/{@code "GAP"}/{@code "LEARNT"} while queued (mirrored
     * verbatim from the server — see {@code SyncManager#applyKnowledgeBankDrafts}); set to
     * {@code "CONFIRMED"}/{@code "SKIPPED"} locally the moment the candidate resolves it (or
     * {@code "LEARNT"}, from {@code "GAP"}, once a training lecture is marked done), ahead of the
     * webapp knowing.
     */
    public String status = "DRAFT";

    @ColumnInfo(name = "ai_assistant_result")
    public String aiAssistantResult;

    /** True once resolved locally but not yet acknowledged by the webapp — resent every sync attempt until it is (see SyncManager). */
    @ColumnInfo(name = "pending_resolution")
    public boolean pendingResolution;
}

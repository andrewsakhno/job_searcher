package com.jobsearcher.android.db.entity;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

@Entity(tableName = "vacancies")
public class VacancyEntity {

    @PrimaryKey
    @NonNull
    @ColumnInfo(name = "job_id")
    public String jobId = "";

    public String title;
    public String company;
    public String locations;  // comma-separated
    public String url;
    public String source;
    public String salary;
    public String skills;     // comma-separated

    @ColumnInfo(name = "discovered_at")
    public String discoveredAt;

    @ColumnInfo(name = "applied_at")
    public String appliedAt;

    public Boolean dismissed;
    public String recruiter;

    @ColumnInfo(name = "last_modified_at")
    public String lastModifiedAt;

    @ColumnInfo(name = "duplicate_of")
    public String duplicateOf;

    @ColumnInfo(name = "posted_at_label")
    public String postedAtLabel;

    @ColumnInfo(name = "pending_applied_at")
    public String pendingAppliedAt;

    @ColumnInfo(name = "pending_dismiss")
    public Boolean pendingDismiss;

    @ColumnInfo(name = "pending_recruiter")
    public String pendingRecruiter;

    @ColumnInfo(name = "cv_match_score")
    public Integer cvMatchScore;

    @ColumnInfo(name = "cv_match_matches")
    public String cvMatchMatches;       // newline-separated

    @ColumnInfo(name = "cv_match_differences")
    public String cvMatchDifferences;   // newline-separated

    @ColumnInfo(name = "cv_match_computed_at")
    public String cvMatchComputedAt;

    public Boolean marked;

    @ColumnInfo(name = "marked_at")
    public String markedAt;

    @ColumnInfo(name = "pending_marked_at")
    public String pendingMarkedAt;

    /** Whether the webapp has a generated tailored CV for this vacancy (webapp-authoritative, set from SyncResponse.generatedCvJobIds on every sync). */
    @ColumnInfo(name = "has_generated_cv")
    public Boolean hasGeneratedCv;
}

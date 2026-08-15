package com.jobsearcher.android.db.entity;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

import java.util.Objects;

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

    /** Real origin host of the posting's URL for aggregator scrapers (e.g. FreeHire); null otherwise.
     *  Not shown anywhere in the UI — only used to apply the "subSources" smart-filter entries
     *  synced from the webapp (see VacancyFilter, VacancyAdapter.FilterContext). */
    @ColumnInfo(name = "sub_source")
    public String subSource;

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

    /** Locally-cached bytes of the tailored-CV PDF, fetched on demand so a re-download needs no
     *  network. Deliberately excluded from equals()/hashCode() below: it is a local-only cache and
     *  must never trigger a VacancyAdapter DiffUtil row re-render. */
    @ColumnInfo(name = "pdf_bytes")
    public byte[] pdfBytes;

    /** Full field-value equality — lets VacancyAdapter's DiffUtil tell a genuinely changed row
     *  apart from an unchanged one it just needs to reposition (see VacancyAdapter.setItems). */
    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof VacancyEntity)) return false;
        VacancyEntity that = (VacancyEntity) o;
        return jobId.equals(that.jobId)
            && Objects.equals(title, that.title)
            && Objects.equals(company, that.company)
            && Objects.equals(locations, that.locations)
            && Objects.equals(url, that.url)
            && Objects.equals(source, that.source)
            && Objects.equals(subSource, that.subSource)
            && Objects.equals(salary, that.salary)
            && Objects.equals(skills, that.skills)
            && Objects.equals(discoveredAt, that.discoveredAt)
            && Objects.equals(appliedAt, that.appliedAt)
            && Objects.equals(dismissed, that.dismissed)
            && Objects.equals(recruiter, that.recruiter)
            && Objects.equals(lastModifiedAt, that.lastModifiedAt)
            && Objects.equals(duplicateOf, that.duplicateOf)
            && Objects.equals(postedAtLabel, that.postedAtLabel)
            && Objects.equals(pendingAppliedAt, that.pendingAppliedAt)
            && Objects.equals(pendingDismiss, that.pendingDismiss)
            && Objects.equals(pendingRecruiter, that.pendingRecruiter)
            && Objects.equals(cvMatchScore, that.cvMatchScore)
            && Objects.equals(cvMatchMatches, that.cvMatchMatches)
            && Objects.equals(cvMatchDifferences, that.cvMatchDifferences)
            && Objects.equals(cvMatchComputedAt, that.cvMatchComputedAt)
            && Objects.equals(marked, that.marked)
            && Objects.equals(markedAt, that.markedAt)
            && Objects.equals(pendingMarkedAt, that.pendingMarkedAt)
            && Objects.equals(hasGeneratedCv, that.hasGeneratedCv);
    }

    @Override
    public int hashCode() {
        return Objects.hash(jobId, title, company, locations, url, source, subSource, salary, skills,
            discoveredAt, appliedAt, dismissed, recruiter, lastModifiedAt, duplicateOf,
            postedAtLabel, pendingAppliedAt, pendingDismiss, pendingRecruiter, cvMatchScore,
            cvMatchMatches, cvMatchDifferences, cvMatchComputedAt, marked, markedAt,
            pendingMarkedAt, hasGeneratedCv);
    }
}

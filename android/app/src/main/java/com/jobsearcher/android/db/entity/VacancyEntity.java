package com.jobsearcher.android.db.entity;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

import java.util.Objects;

// Indices back the Vacancies-tab hot paths: discovered_at for the list's ORDER BY (first
// activity's default sort), applied_at/dismissed for findAppliedCompaniesLower()/action filtering
// (run on every apply/dismiss/mark), company for the "already applied to this company" pill lookup.
@Entity(tableName = "vacancies", indices = {
    @Index("discovered_at"),
    @Index("applied_at"),
    @Index("dismissed"),
    @Index("company")
})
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

    /** VectorMatchService's free, LLM-generation-free % match — structural sibling of the cv_match_*
     *  columns above (see VectorMatchController/VectorMatchService on the webapp). */
    @ColumnInfo(name = "cv_match_vector_score")
    public Integer cvMatchVectorScore;

    @ColumnInfo(name = "cv_match_vector_missing_skills")
    public String cvMatchVectorMissingSkills;   // newline-separated

    @ColumnInfo(name = "cv_match_vector_computed_at")
    public String cvMatchVectorComputedAt;

    public Boolean marked;

    @ColumnInfo(name = "marked_at")
    public String markedAt;

    @ColumnInfo(name = "pending_marked_at")
    public String pendingMarkedAt;

    /** Webapp-authoritative "recommended" flag (set only by the MCP model, mirrored on every sync). Android can only clear it. */
    public Boolean recommended;

    /** Webapp-authoritative "imported" flag (set only by the MCP model, one-way sync, display-only icon). */
    public Boolean imported;

    /** Webapp's numeric job_postings.id (display-only; null until the row is next synced after the column was added). */
    @ColumnInfo(name = "server_id")
    public Long serverId;

    /** Set when the user cleared {@link #recommended} locally and the webapp hasn't acked it yet (sent as SyncRequest.recommendedClears). */
    @ColumnInfo(name = "pending_recommended_clear")
    public Boolean pendingRecommendedClear;

    /** Whether the webapp has a generated tailored CV for this vacancy (webapp-authoritative, set from SyncResponse.generatedCvJobIds on every sync). */
    @ColumnInfo(name = "has_generated_cv")
    public Boolean hasGeneratedCv;

    /** Set by a sync when the webapp no longer has this job_id (compacted or pruned from
     *  activeJobIds) — the row is kept locally and shown with a "no longer available" styling
     *  instead of being deleted outright, so a pill the user was just looking at doesn't vanish
     *  mid-session. Cleared automatically if the same job_id ever reappears in a later sync
     *  (upsertAll REPLACEs the row with a fresh entity that has this null). */
    @ColumnInfo(name = "removed_remotely")
    public Boolean removedRemotely;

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
            && Objects.equals(cvMatchVectorScore, that.cvMatchVectorScore)
            && Objects.equals(cvMatchVectorMissingSkills, that.cvMatchVectorMissingSkills)
            && Objects.equals(cvMatchVectorComputedAt, that.cvMatchVectorComputedAt)
            && Objects.equals(marked, that.marked)
            && Objects.equals(markedAt, that.markedAt)
            && Objects.equals(pendingMarkedAt, that.pendingMarkedAt)
            && Objects.equals(recommended, that.recommended)
            && Objects.equals(imported, that.imported)
            && Objects.equals(serverId, that.serverId)
            && Objects.equals(pendingRecommendedClear, that.pendingRecommendedClear)
            && Objects.equals(hasGeneratedCv, that.hasGeneratedCv)
            && Objects.equals(removedRemotely, that.removedRemotely);
    }

    @Override
    public int hashCode() {
        return Objects.hash(jobId, title, company, locations, url, source, subSource, salary, skills,
            discoveredAt, appliedAt, dismissed, recruiter, lastModifiedAt, duplicateOf,
            postedAtLabel, pendingAppliedAt, pendingDismiss, pendingRecruiter, cvMatchScore,
            cvMatchMatches, cvMatchDifferences, cvMatchComputedAt, cvMatchVectorScore,
            cvMatchVectorMissingSkills, cvMatchVectorComputedAt, marked, markedAt,
            pendingMarkedAt, recommended, imported, serverId, pendingRecommendedClear, hasGeneratedCv, removedRemotely);
    }
}

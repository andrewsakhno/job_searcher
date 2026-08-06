package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * Snapshot of a {@link JobPosting} taken the moment it's marked applied. Deliberately NOT a JPA
 * {@code @SecondaryTable}/relation of {@code JobPosting} — it must outlive the source posting's
 * row in {@code job_postings}, which gets deleted by both {@code JobPostingManager.compact()}
 * (archival) and {@code JobPostingRepository.deleteOlderThan()} (retention cleanup). {@link
 * #jobPostingId} is therefore an FK-by-convention only (same pattern as {@code
 * KnowledgeBankEntry.projectId}, see ARCHITECTURE.md section 6) — not a managed/enforced relation,
 * so those deletes never cascade into this table.
 */
@Entity
@Table(name = "job_posting_applied", indexes = {
    @Index(name = "idx_jpa_company", columnList = "company")
})
public class AppliedVacancy {

    /** Same value as the source {@code JobPosting.id} at snapshot time — not a managed FK, see class doc. */
    @Id
    @Column(name = "job_posting_id")
    private Long jobPostingId;

    @Column(name = "job_id")
    private String jobId;

    private String title;
    private String company;

    @Column(columnDefinition = "TEXT")
    private String skills;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(name = "applied_at")
    private LocalDateTime appliedAt;

    protected AppliedVacancy() {}

    public AppliedVacancy(JobPosting job) {
        this.jobPostingId = job.getId();
        this.jobId = job.getJobId();
        this.title = job.getTitle();
        this.company = job.getCompany();
        this.skills = job.getSkills();
        this.description = job.getDescription();
        this.appliedAt = job.getAppliedAt() != null ? job.getAppliedAt() : LocalDateTime.now();
    }

    public Long getJobPostingId() { return jobPostingId; }
    public String getJobId() { return jobId; }
    public String getTitle() { return title; }
    public String getCompany() { return company; }
    public String getSkills() { return skills; }
    public String getDescription() { return description; }
    public LocalDateTime getAppliedAt() { return appliedAt; }
}

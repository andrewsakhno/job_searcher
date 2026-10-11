package com.jobsearcher.manager;

import com.jobsearcher.model.ArchivedJobPosting;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.repository.ArchivedJobPostingRepository;
import com.jobsearcher.repository.JobPostingRepository;
import com.jobsearcher.service.SkillCanonicalizationService;
import com.jobsearcher.service.SkillGapService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Service
@Transactional
public class JobPostingManager {

    private final JobPostingRepository repository;
    private final ArchivedJobPostingRepository archivedRepository;
    private final SkillCanonicalizationService skillCanonicalizationService;

    public JobPostingManager(JobPostingRepository repository,
                             ArchivedJobPostingRepository archivedRepository,
                             SkillCanonicalizationService skillCanonicalizationService) {
        this.repository = repository;
        this.archivedRepository = archivedRepository;
        this.skillCanonicalizationService = skillCanonicalizationService;
    }

    public long count(Specification<JobPosting> spec) {
        return repository.count(spec);
    }

    public Optional<JobPosting> findByJobId(String jobId) {
        return repository.findByJobId(jobId);
    }

    public boolean existsMarked() {
        return repository.existsByMarkedTrue();
    }

    @Transactional(readOnly = true)
    public List<JobPosting> findRecommended() {
        return repository.findByRecommendedTrue();
    }

    /** Backs the "Auto-apply marked" batch runner — see {@code JobPostingRepository#findByMarkedTrueOrderByMarkedAtAsc}. */
    @Transactional(readOnly = true)
    public List<JobPosting> findMarked() {
        return repository.findByMarkedTrueOrderByMarkedAtAsc();
    }

    /** Every vacancy the user has applied to ({@code appliedAt} set), newest application first — for the `/applications` page. */
    @Transactional(readOnly = true)
    public List<JobPosting> findApplied() {
        return repository.findByAppliedAtIsNotNullOrderByAppliedAtDesc();
    }

    public JobPosting save(JobPosting job) {
        return repository.save(job);
    }

    /**
     * Merges a freshly-scraped {@link JobPosting} into an existing persisted one, preserving
     * fields the scraper doesn't return (id, jobId, applied/dismissed state, etc.) and skipping
     * null/empty fresh values so a partial scrape never clears existing data.
     */
    public JobPosting refreshJobInPlace(JobPosting existing, JobPosting fresh) {
        existing.setTitle(fresh.getTitle());
        if (fresh.getCompany() != null) existing.setCompany(fresh.getCompany());
        if (fresh.getSalary() != null)  existing.setSalary(fresh.getSalary());
        existing.setUrl(fresh.getUrl());
        if (fresh.getSkills() != null) {
            existing.setSkillEntities(skillCanonicalizationService.resolveSkills(fresh.getSkills(), skillCanonicalizationService.loadSkillCache()));
        }
        if (fresh.getRoles() != null) {
            existing.setRoles(skillCanonicalizationService.canonicalize(fresh.getRoles(), skillCanonicalizationService.loadCanonicalRoles()));
        }
        if (fresh.getLocations() != null && !fresh.getLocations().isEmpty())
            existing.setLocations(fresh.getLocations());
        if (fresh.getDescription() != null && !fresh.getDescription().isBlank()) existing.setDescription(fresh.getDescription());
        if (fresh.getPostedAtLabel() != null) existing.setPostedAtLabel(fresh.getPostedAtLabel());
        existing.setLastModifiedAt(java.time.LocalDateTime.now());
        return repository.save(existing);
    }

    /**
     * Unions an origin scraper's richer skill/must-have list (see {@code VacancyDescriptionRefresher})
     * into an aggregator-sourced job's existing tags, adding only names not already present (case-
     * insensitively) so the aggregator's own broader tags are never dropped. No-op (no save) if
     * nothing new is added.
     */
    public JobPosting mergeOriginSkills(JobPosting existing, String incomingSkillsCsv) {
        if (incomingSkillsCsv == null || incomingSkillsCsv.isBlank()) return existing;

        java.util.LinkedHashSet<String> merged = new java.util.LinkedHashSet<>();
        java.util.Set<String> seenLower = new java.util.HashSet<>();
        String currentCsv = existing.getSkills();
        if (currentCsv != null) {
            for (String t : currentCsv.split(",")) {
                String v = t.trim();
                if (!v.isBlank() && seenLower.add(v.toLowerCase())) merged.add(v);
            }
        }
        boolean added = false;
        for (String t : incomingSkillsCsv.split(",")) {
            String v = t.trim();
            if (!v.isBlank() && seenLower.add(v.toLowerCase())) {
                merged.add(v);
                added = true;
            }
        }
        if (!added) return existing;

        existing.setSkillEntities(skillCanonicalizationService.resolveSkills(
                String.join(", ", merged), skillCanonicalizationService.loadSkillCache()));
        return repository.save(existing);
    }

    public Page<JobPosting> findAll(Specification<JobPosting> spec, Pageable pageable) {
        return repository.findAll(spec, pageable);
    }

    public List<JobPosting> findAll(Specification<JobPosting> spec) {
        return repository.findAll(spec);
    }

    public int compact(Specification<JobPosting> spec) {
        List<JobPosting> toArchive = repository.findAll(spec);
        for (JobPosting job : toArchive) {
            archivedRepository.save(new ArchivedJobPosting(job));
        }
        repository.deleteAll(toArchive);
        return toArchive.size();
    }

    /**
     * Hard-deletes archived vacancies discovered before {@code cutoff}, no exceptions for applied
     * ones — a vacancy that old is assumed gone from the source site regardless of application state.
     * Deletes child rows (locations/skills/roles) first since the FKs have no ON DELETE CASCADE.
     */
    public int purgeArchived(java.time.LocalDateTime cutoff) {
        archivedRepository.deletePurgeableLocations(cutoff);
        archivedRepository.deletePurgeableSkills(cutoff);
        archivedRepository.deletePurgeableRoles(cutoff);
        return archivedRepository.deletePurgeableVacancies(cutoff);
    }

    public List<JobPosting> findPendingAndroidSync() {
        return repository.findPendingAndroidSync();
    }

    public void markAndroidDelivered(List<String> jobIds) {
        if (jobIds.isEmpty()) return;
        repository.markAndroidDelivered(jobIds);
    }

    public void confirmAndroidSynced(List<String> jobIds) {
        if (jobIds == null || jobIds.isEmpty()) return;
        repository.confirmAndroidSynced(jobIds);
    }

    public List<JobPosting> findAll() {
        return repository.findAll();
    }

    public Optional<ArchivedJobPosting> findArchivedByJobId(String jobId) {
        return archivedRepository.findByJobId(jobId);
    }

    public List<String> findArchivedExistingIds(List<String> ids) {
        return archivedRepository.findExistingIds(ids);
    }

    /** jobIds compacted (moved to {@code archived_vacancies}) since {@code since} — used by Android sync to prune them locally. */
    public List<String> findArchivedJobIdsSince(java.time.LocalDateTime since) {
        return archivedRepository.findJobIdsArchivedSince(since);
    }

    /** Every jobId currently in {@code job_postings} — full reconciliation list for Android sync. */
    public List<String> findAllJobIds() {
        return repository.findAllJobIds();
    }

    public List<String> findDistinctLocations(String keyword) {
        return repository.findDistinctLocations(keyword);
    }

    public List<String> findDistinctCompanies(String keyword) {
        return repository.findDistinctCompanies(keyword);
    }

    public List<String> findDistinctSources(String keyword) {
        return repository.findDistinctSources(keyword);
    }

    public List<String> findDistinctSubSources(String keyword) {
        return repository.findDistinctSubSources(keyword);
    }

    public List<String> findDistinctSkills(String keyword) {
        return repository.findDistinctSkills(keyword);
    }

    public List<SkillGapService.SkillOccurrence> findActiveSkillOccurrences() {
        return repository.findActiveSkillOccurrences().stream()
                .map(row -> new SkillGapService.SkillOccurrence(row.getSkill(), row.getTitle(), row.getDescription()))
                .toList();
    }

    /** Candidate pairs for manual review — see {@code JobPostingRepository#findPossibleRepostDuplicates}. */
    @Transactional(readOnly = true)
    public List<JobPostingRepository.PossibleRepostDuplicate> findPossibleRepostDuplicates() {
        return repository.findPossibleRepostDuplicates();
    }

}

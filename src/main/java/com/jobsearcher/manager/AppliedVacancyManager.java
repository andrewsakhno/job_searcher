package com.jobsearcher.manager;

import com.jobsearcher.model.AppliedVacancy;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.repository.AppliedVacancyRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.Set;

@Service
@Transactional
public class AppliedVacancyManager {

    private final AppliedVacancyRepository repository;

    public AppliedVacancyManager(AppliedVacancyRepository repository) {
        this.repository = repository;
    }

    /** Idempotent snapshot insert — mirrors {@code appliedAt}'s own first-write-wins semantics. */
    public void recordApplication(JobPosting job) {
        if (job.getId() == null || repository.existsById(job.getId())) return;
        repository.save(new AppliedVacancy(job));
    }

    /** Lower-cased company names with at least one applied vacancy — backs the "already applied to this company" highlight. */
    @Transactional(readOnly = true)
    public Set<String> findAppliedCompaniesLower() {
        return new HashSet<>(repository.findDistinctCompaniesLower());
    }

    /** Every applied snapshot for a company, most recent first — backs {@code VacancyDeviationService}'s comparison. */
    @Transactional(readOnly = true)
    public java.util.List<AppliedVacancy> findByCompany(String company) {
        return repository.findByCompanyIgnoreCaseOrderByAppliedAtDesc(company);
    }
}

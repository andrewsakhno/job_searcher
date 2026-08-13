package com.jobsearcher.repository;

import com.jobsearcher.model.AppliedVacancy;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

public interface AppliedVacancyRepository extends JpaRepository<AppliedVacancy, Long> {

    @Query("SELECT DISTINCT LOWER(a.company) FROM AppliedVacancy a WHERE a.company IS NOT NULL AND a.company <> ''")
    List<String> findDistinctCompaniesLower();

    /** Every applied snapshot for a company (case-insensitive), most recent first — backs the vacancy-deviation comparison. */
    List<AppliedVacancy> findByCompanyIgnoreCaseOrderByAppliedAtDesc(String company);

    /**
     * One-time backfill for rows carried over from when this table was a JPA {@code @SecondaryTable}
     * of {@code JobPosting} (only {@code job_posting_id}/{@code applied_at} existed then). Idempotent
     * — no-op once every row has a company. See {@code AppliedVacancyBackfillRunner}. A row whose
     * source posting has since been deleted (archived/cleaned up) is simply skipped, staying without
     * a snapshot rather than being fabricated from nothing.
     */
    @Modifying
    @Transactional
    @Query(value = """
            UPDATE job_posting_applied jpa
            SET job_id = jp.job_id,
                title = jp.title,
                company = jp.company,
                skills = (SELECT string_agg(sk.name, ', ') FROM vacancy_skills vs JOIN skills sk ON sk.id = vs.skill_id WHERE vs.job_id = jp.id),
                description = jp.description
            FROM job_postings jp
            WHERE jp.id = jpa.job_posting_id
              AND jpa.company IS NULL
            """, nativeQuery = true)
    int backfillSnapshotFromJobPostings();
}

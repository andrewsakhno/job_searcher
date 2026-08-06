package com.jobsearcher.android.db.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Update;

import com.jobsearcher.android.db.entity.VacancyEntity;

import java.util.List;

@Dao
public interface VacancyDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsertAll(List<VacancyEntity> vacancies);

    @Update
    void update(VacancyEntity vacancy);

    @Query("SELECT * FROM vacancies WHERE " +
           "(:keyword = '' OR LOWER(title) LIKE '%' || LOWER(:keyword) || '%' " +
           "OR LOWER(company) LIKE '%' || LOWER(:keyword) || '%') " +
           "ORDER BY discovered_at DESC")
    LiveData<List<VacancyEntity>> searchLive(String keyword);

    @Query("SELECT * FROM vacancies WHERE " +
           "(:keyword = '' OR LOWER(title) LIKE '%' || LOWER(:keyword) || '%' " +
           "OR LOWER(company) LIKE '%' || LOWER(:keyword) || '%') " +
           "ORDER BY discovered_at DESC")
    List<VacancyEntity> searchOnce(String keyword);

    @Query("SELECT COUNT(*) FROM vacancies")
    int countAll();

    @Query("SELECT job_id FROM vacancies WHERE job_id IN (:jobIds)")
    List<String> findExistingJobIds(List<String> jobIds);

    @Query("SELECT * FROM vacancies WHERE job_id = :jobId LIMIT 1")
    VacancyEntity findByJobId(String jobId);

    @Query("SELECT * FROM vacancies WHERE applied_at IS NOT NULL ORDER BY applied_at DESC")
    LiveData<List<VacancyEntity>> findAppliedLive();

    @Query("SELECT DISTINCT LOWER(company) FROM vacancies WHERE applied_at IS NOT NULL AND company IS NOT NULL AND company != ''")
    List<String> findAppliedCompaniesLower();

    @Query("SELECT * FROM vacancies WHERE " +
           "pending_applied_at IS NOT NULL OR pending_dismiss = 1 OR pending_recruiter IS NOT NULL")
    List<VacancyEntity> findPendingStatusUpdates();

    @Query("UPDATE vacancies SET applied_at = :appliedAt, pending_applied_at = :appliedAt WHERE job_id = :jobId")
    void applyVacancy(String jobId, String appliedAt);

    @Query("UPDATE vacancies SET dismissed = 1, pending_dismiss = 1 WHERE job_id = :jobId")
    void dismissVacancy(String jobId);

    @Query("UPDATE vacancies SET pending_applied_at = NULL, pending_dismiss = NULL, pending_recruiter = NULL WHERE job_id = :jobId")
    void clearPending(String jobId);

    @Query("SELECT * FROM vacancies WHERE pending_marked_at IS NOT NULL")
    List<VacancyEntity> findPendingMarkedUpdates();

    @Query("UPDATE vacancies SET marked = :marked, marked_at = :markedAt, pending_marked_at = :markedAt WHERE job_id = :jobId")
    void setMarked(String jobId, boolean marked, String markedAt);

    @Query("UPDATE vacancies SET pending_marked_at = NULL WHERE job_id = :jobId")
    void clearMarkedPending(String jobId);

    @Query("UPDATE vacancies SET has_generated_cv = 0")
    void clearGeneratedCvFlags();

    @Query("UPDATE vacancies SET has_generated_cv = 1 WHERE job_id IN (:jobIds)")
    void markGeneratedCv(List<String> jobIds);

    @Query("SELECT pdf_bytes FROM vacancies WHERE job_id = :jobId")
    byte[] getPdfBytes(String jobId);

    @Query("UPDATE vacancies SET pdf_bytes = :bytes WHERE job_id = :jobId")
    void updatePdfBytes(String jobId, byte[] bytes);

    @Query("SELECT job_id FROM vacancies")
    List<String> getAllJobIds();

    @Query("DELETE FROM vacancies")
    void deleteAll();

    @Query("DELETE FROM vacancies WHERE job_id IN (:jobIds)")
    void deleteByJobIds(List<String> jobIds);
}

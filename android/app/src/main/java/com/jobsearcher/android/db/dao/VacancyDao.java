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

    // pdf_bytes lives in its own table now (VacancyPdfEntity/VacancyPdfDao) — SELECT * here no
    // longer risks pulling a possibly-large cached-CV BLOB into every list/search load.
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

    // Batched counterpart to clearPending(), used by SyncManager to clear every just-acked pending
    // status update in one UPDATE instead of one per row — a user who applies/dismisses several
    // vacancies while offline previously produced that many individual write transactions right
    // after the sync response came back.
    @Query("UPDATE vacancies SET pending_applied_at = NULL, pending_dismiss = NULL, pending_recruiter = NULL WHERE job_id IN (:jobIds)")
    void clearPendingBatch(List<String> jobIds);

    @Query("SELECT * FROM vacancies WHERE pending_marked_at IS NOT NULL")
    List<VacancyEntity> findPendingMarkedUpdates();

    @Query("UPDATE vacancies SET marked = :marked, marked_at = :markedAt, pending_marked_at = :markedAt WHERE job_id = :jobId")
    void setMarked(String jobId, boolean marked, String markedAt);

    @Query("UPDATE vacancies SET pending_marked_at = NULL WHERE job_id = :jobId")
    void clearMarkedPending(String jobId);

    /** Batched counterpart to clearMarkedPending(), same rationale as clearPendingBatch(). */
    @Query("UPDATE vacancies SET pending_marked_at = NULL WHERE job_id IN (:jobIds)")
    void clearMarkedPendingBatch(List<String> jobIds);

    @Query("UPDATE vacancies SET has_generated_cv = 0")
    void clearGeneratedCvFlags();

    @Query("UPDATE vacancies SET has_generated_cv = 1 WHERE job_id IN (:jobIds)")
    void markGeneratedCv(List<String> jobIds);

    @Query("SELECT job_id FROM vacancies")
    List<String> getAllJobIds();

    @Query("DELETE FROM vacancies")
    void deleteAll();

    // Soft-delete: the webapp no longer has these job_ids, but the row stays so an already-shown
    // pill doesn't just vanish — see VacancyEntity#removedRemotely and VacancyAdapter's styling.
    @Query("UPDATE vacancies SET removed_remotely = 1 WHERE job_id IN (:jobIds)")
    void markRemovedRemotely(List<String> jobIds);

    @Query("SELECT job_id FROM vacancies WHERE removed_remotely = 1")
    List<String> getRemovedRemotelyJobIds();

    // Second-stage hard-delete: only called for job_ids already soft-deleted (removed_remotely = 1)
    // by a previous sync that are still absent this sync too — see SyncManager#applyResponse.
    @Query("DELETE FROM vacancies WHERE job_id IN (:jobIds)")
    void deleteByJobIds(List<String> jobIds);
}

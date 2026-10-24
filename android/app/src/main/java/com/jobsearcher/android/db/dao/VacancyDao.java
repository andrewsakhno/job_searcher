package com.jobsearcher.android.db.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Transaction;
import androidx.room.Update;

import com.google.gson.JsonObject;
import com.jobsearcher.android.db.entity.OutboxRecordEntity;
import com.jobsearcher.android.db.entity.VacancyEntity;
import com.jobsearcher.android.sync.OutboxWriter;
import com.jobsearcher.android.sync.VacancyApplier;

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

    // @Transaction: the inbox drain deletes/inserts rows concurrently; iterating a cursor while the row
    // count shifts under it throws SQLiteBlobTooBigException ("Row too big to fit into CursorWindow").
    @Transaction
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

    // ---- user actions ----
    // Each one changes the row locally AND queues a PARTIAL outbox record in the same transaction, so a
    // change can never be applied without being queued (see com.jobsearcher.android.sync). The old
    // pending_* columns are no longer written.

    @Insert
    void insertOutbox(OutboxRecordEntity record);

    @Query("UPDATE vacancies SET applied_at = :appliedAt WHERE job_id = :jobId")
    void setAppliedLocal(String jobId, String appliedAt);

    @Query("UPDATE vacancies SET dismissed = 1 WHERE job_id = :jobId")
    void setDismissedLocal(String jobId);

    @Query("UPDATE vacancies SET marked = :marked, marked_at = :markedAt WHERE job_id = :jobId")
    void setMarkedLocal(String jobId, boolean marked, String markedAt);

    @Query("UPDATE vacancies SET recommended = 0 WHERE job_id = :jobId")
    void clearRecommendedLocal(String jobId);

    @Transaction
    default void applyVacancy(String jobId, String appliedAt) {
        setAppliedLocal(jobId, appliedAt);
        JsonObject f = new JsonObject();
        f.addProperty("appliedAt", appliedAt);
        insertOutbox(OutboxWriter.partial(VacancyApplier.ENTITY, jobId, f));
    }

    @Transaction
    default void dismissVacancy(String jobId) {
        setDismissedLocal(jobId);
        JsonObject f = new JsonObject();
        f.addProperty("dismissed", true);
        insertOutbox(OutboxWriter.partial(VacancyApplier.ENTITY, jobId, f));
    }

    @Transaction
    default void setMarked(String jobId, boolean marked, String markedAt) {
        setMarkedLocal(jobId, marked, markedAt);
        JsonObject f = new JsonObject();
        f.addProperty("marked", marked);
        f.addProperty("markedAt", markedAt);
        insertOutbox(OutboxWriter.partial(VacancyApplier.ENTITY, jobId, f));
    }

    /** Clear-only: the flag is set exclusively by the MCP model, the device can only un-recommend. */
    @Transaction
    default void clearRecommended(String jobId) {
        clearRecommendedLocal(jobId);
        JsonObject f = new JsonObject();
        f.addProperty("recommended", false);
        insertOutbox(OutboxWriter.partial(VacancyApplier.ENTITY, jobId, f));
    }

    // ---- reconcile ----

    /** Vacancies held with complete data (their numeric webapp id is known). */
    @Query("SELECT job_id FROM vacancies WHERE server_id IS NOT NULL")
    List<String> jobIdsWithServerId();

    /** Vacancies stored before the numeric id existed — the webapp resends them in full. */
    @Query("SELECT job_id FROM vacancies WHERE server_id IS NULL")
    List<String> jobIdsWithoutServerId();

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

    // Same second stage, but skips rows a FULL record has meanwhile revived (removed_remotely cleared).
    @Query("DELETE FROM vacancies WHERE removed_remotely = 1 AND job_id IN (:jobIds)")
    void deleteStillRemovedRemotely(List<String> jobIds);
}

package com.jobsearcher.android.db.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Update;

import com.jobsearcher.android.db.entity.KnowledgeBankEntryEntity;

import java.util.List;

@Dao
public interface KnowledgeBankEntryDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsertAll(List<KnowledgeBankEntryEntity> entries);

    @Update
    void update(KnowledgeBankEntryEntity entry);

    @Query("DELETE FROM knowledge_bank_entries WHERE id IN (:ids)")
    void deleteByIds(List<Long> ids);

    /** The AI Assistant tab's whole queue — not-yet-started/in-progress dialogues, untrained skill gaps, and skills ready for their post-training quiz. */
    @Query("SELECT * FROM knowledge_bank_entries WHERE status IN ('DRAFT', 'IN_PROGRESS', 'GAP', 'LEARNT') ORDER BY id ASC")
    LiveData<List<KnowledgeBankEntryEntity>> draftQueueLive();

    @Query("SELECT * FROM knowledge_bank_entries WHERE id = :id")
    KnowledgeBankEntryEntity findById(long id);

    /** Resolved-locally-but-not-yet-acked rows — resent on every sync attempt until the webapp confirms them. */
    @Query("SELECT * FROM knowledge_bank_entries WHERE pending_resolution = 1")
    List<KnowledgeBankEntryEntity> findPendingResolutions();

    /** Full snapshot used by SyncManager to resolve "existing entity by id" and "which local ids are
     *  now stale" in one query, instead of a separate findById() per incoming/local draft. */
    @Query("SELECT * FROM knowledge_bank_entries")
    List<KnowledgeBankEntryEntity> getAll();
}

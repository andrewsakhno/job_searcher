package com.jobsearcher.android.db.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Update;

import com.jobsearcher.android.db.entity.InboxRecordEntity;
import com.jobsearcher.android.db.entity.OutboxRecordEntity;
import com.jobsearcher.android.db.entity.ProcessedRecordEntity;

import java.util.List;

@Dao
public interface SyncQueueDao {

    // ---- outbox ----

    @Insert
    void insertOutbox(OutboxRecordEntity record);

    @Query("SELECT * FROM sync_outbox ORDER BY seq")
    List<OutboxRecordEntity> allOutbox();

    @Query("SELECT * FROM sync_outbox WHERE entity = :entity AND entity_key = :key")
    List<OutboxRecordEntity> outboxFor(String entity, String key);

    @Update
    void updateOutbox(OutboxRecordEntity record);

    @Query("DELETE FROM sync_outbox WHERE seq = :seq")
    void deleteOutbox(long seq);

    /** Drops records the webapp has stored (acked); anything created after the request was built stays queued. */
    @Query("DELETE FROM sync_outbox WHERE uuid IN (:uuids)")
    void deleteOutboxByUuids(List<String> uuids);

    // ---- inbox ----

    /** Ignores a record already stored (duplicate delivery after a lost ack). */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    long insertInbox(InboxRecordEntity record);

    @Query("SELECT uuid FROM sync_processed WHERE uuid IN (:uuids)")
    List<String> processedAmong(List<String> uuids);

    @Query("SELECT * FROM sync_inbox ORDER BY seq DESC LIMIT 1")
    InboxRecordEntity newestInbox();

    @Query("SELECT * FROM sync_inbox WHERE entity = :entity AND entity_key = :key")
    List<InboxRecordEntity> inboxFor(String entity, String key);

    @Update
    void updateInbox(List<InboxRecordEntity> records);

    @Query("DELETE FROM sync_inbox WHERE seq IN (:seqs)")
    void deleteInbox(List<Long> seqs);

    @Query("SELECT COUNT(*) FROM sync_inbox")
    int inboxCount();

    /** Drives the "processing" status line. */
    @Query("SELECT COUNT(*) FROM sync_inbox")
    LiveData<Integer> inboxCountLive();

    // ---- processed ids ----

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insertProcessed(List<ProcessedRecordEntity> ids);

    @Query("DELETE FROM sync_processed WHERE processed_at < :cutoff")
    void purgeProcessedBefore(long cutoff);
}

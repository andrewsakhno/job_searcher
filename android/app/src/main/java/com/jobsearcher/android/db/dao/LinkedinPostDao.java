package com.jobsearcher.android.db.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Transaction;
import androidx.room.Update;

import com.jobsearcher.android.db.entity.LinkedinPostEntity;
import com.jobsearcher.android.db.entity.OutboxRecordEntity;
import com.jobsearcher.android.sync.LinkedinPostApplier;
import com.jobsearcher.android.sync.OutboxWriter;

import java.util.List;

@Dao
public interface LinkedinPostDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insertAll(List<LinkedinPostEntity> posts);

    @Query("SELECT * FROM linkedin_posts WHERE pending_delete = 0 ORDER BY scraped_at DESC")
    LiveData<List<LinkedinPostEntity>> allLive();

    @Query("SELECT * FROM linkedin_posts WHERE id = :id LIMIT 1")
    LinkedinPostEntity findById(long id);

    @Query("SELECT * FROM linkedin_posts WHERE id = :id LIMIT 1")
    LiveData<LinkedinPostEntity> liveById(long id);

    @Update
    void update(LinkedinPostEntity post);

    @Query("DELETE FROM linkedin_posts WHERE id = :id")
    void deleteById(long id);

    @Query("SELECT id FROM linkedin_posts")
    List<Long> allIds();

    @Query("UPDATE linkedin_posts SET pending_delete = 1 WHERE id = :id")
    void setDeletedLocal(long id);

    @Insert
    void insertOutbox(OutboxRecordEntity record);

    /** A swipe-to-delete gesture: hides the row immediately and queues a PARTIAL outbox record. */
    @Transaction
    default void delete(long id) {
        setDeletedLocal(id);
        insertOutbox(OutboxWriter.flag(LinkedinPostApplier.ENTITY, String.valueOf(id), "deleted"));
    }
}

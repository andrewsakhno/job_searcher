package com.jobsearcher.android.db.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Transaction;
import androidx.room.Update;

import com.jobsearcher.android.db.entity.FacebookPostEntity;
import com.jobsearcher.android.db.entity.OutboxRecordEntity;
import com.jobsearcher.android.sync.FacebookPostApplier;
import com.jobsearcher.android.sync.OutboxWriter;

import java.util.List;

@Dao
public interface FacebookPostDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insertAll(List<FacebookPostEntity> posts);

    @Query("DELETE FROM facebook_posts")
    void deleteAll();

    /** Excludes posts swiped away or hidden locally but not yet confirmed by the webapp — see {@link #delete}/{@link #hide}. */
    @Query("SELECT * FROM facebook_posts WHERE pending_delete = 0 AND pending_hidden = 0 ORDER BY scraped_at DESC")
    LiveData<List<FacebookPostEntity>> allLive();

    @Insert
    void insertOutbox(OutboxRecordEntity record);

    @Query("SELECT * FROM facebook_posts WHERE id = :id LIMIT 1")
    FacebookPostEntity findById(long id);

    @Update
    void update(FacebookPostEntity post);

    @Query("DELETE FROM facebook_posts WHERE id = :id")
    void deleteById(long id);

    @Query("SELECT id FROM facebook_posts")
    List<Long> allIds();

    @Query("UPDATE facebook_posts SET pending_delete = 1 WHERE id = :id")
    void setDeletedLocal(long id);

    @Query("UPDATE facebook_posts SET pending_hidden = 1 WHERE id = :id")
    void setHiddenLocal(long id);

    @Query("UPDATE facebook_posts SET pending_useful = 1, useful = 1 WHERE id = :id")
    void setUsefulLocal(long id);

    // The three user actions below hide/flag the row immediately (allLive() excludes pending_delete /
    // pending_hidden) and queue a PARTIAL outbox record in the same transaction.

    /** A swipe-to-delete gesture. */
    @Transaction
    default void delete(long id) {
        setDeletedLocal(id);
        insertOutbox(OutboxWriter.flag(FacebookPostApplier.ENTITY, String.valueOf(id), "deleted"));
    }

    /** The pill's "Скрыть" button. */
    @Transaction
    default void hide(long id) {
        setHiddenLocal(id);
        insertOutbox(OutboxWriter.flag(FacebookPostApplier.ENTITY, String.valueOf(id), "hidden"));
    }

    /** The pill's "Полезно" button. */
    @Transaction
    default void markUseful(long id) {
        setUsefulLocal(id);
        insertOutbox(OutboxWriter.flag(FacebookPostApplier.ENTITY, String.valueOf(id), "useful"));
    }
}

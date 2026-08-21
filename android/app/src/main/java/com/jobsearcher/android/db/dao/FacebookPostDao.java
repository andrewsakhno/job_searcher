package com.jobsearcher.android.db.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import com.jobsearcher.android.db.entity.FacebookPostEntity;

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

    /** A swipe-to-delete gesture — hides the post immediately; picked up by the next sync's push (see {@link #findPendingDeleteIds}). */
    @Query("UPDATE facebook_posts SET pending_delete = 1 WHERE id = :id")
    void delete(long id);

    @Query("SELECT id FROM facebook_posts WHERE pending_delete = 1")
    List<Long> findPendingDeleteIds();

    /** The pill's "Скрыть" button — hides the post immediately (excluded by {@link #allLive}); picked up by the next sync's push (see {@link #findPendingHiddenIds}). */
    @Query("UPDATE facebook_posts SET pending_hidden = 1 WHERE id = :id")
    void hide(long id);

    @Query("SELECT id FROM facebook_posts WHERE pending_hidden = 1")
    List<Long> findPendingHiddenIds();

    /** The pill's "Полезно" button — flags the post as useful immediately (so the button renders active without waiting for the next sync round-trip) and picked up by the next sync's push (see {@link #findPendingUsefulIds}). */
    @Query("UPDATE facebook_posts SET pending_useful = 1, useful = 1 WHERE id = :id")
    void markUseful(long id);

    @Query("SELECT id FROM facebook_posts WHERE pending_useful = 1")
    List<Long> findPendingUsefulIds();
}

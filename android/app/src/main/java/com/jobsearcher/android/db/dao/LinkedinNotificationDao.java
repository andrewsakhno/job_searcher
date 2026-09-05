package com.jobsearcher.android.db.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import com.jobsearcher.android.db.entity.LinkedinNotificationEntity;

import java.util.List;

@Dao
public interface LinkedinNotificationDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insertAll(List<LinkedinNotificationEntity> entries);

    @Query("DELETE FROM linkedin_notifications")
    void deleteAll();

    /** Excludes rows swiped away locally but not yet confirmed dismissed by the webapp — see {@link #dismiss}. */
    @Query("SELECT * FROM linkedin_notifications WHERE pending_dismiss = 0 ORDER BY inserted_at DESC")
    LiveData<List<LinkedinNotificationEntity>> allLive();

    /** A swipe on a pill row — hides it immediately; picked up by the next sync's push (see {@link #findPendingDismissIds}). */
    @Query("UPDATE linkedin_notifications SET pending_dismiss = 1 WHERE id = :id")
    void dismiss(long id);

    @Query("SELECT id FROM linkedin_notifications WHERE pending_dismiss = 1")
    List<Long> findPendingDismissIds();

    /** Ids awaiting {@code sent} before this sync's full replace runs — used to detect which ones just resolved, see {@code SyncManager#applyLinkedinNotifications}. */
    @Query("SELECT id FROM linkedin_notifications WHERE sent = 0")
    List<Long> findNotSentIds();

    /** Used by {@code FcmService} to drop a just-arrived push for a draft the local mirror already knows is resolved — see its call site for why this can happen despite the FCM-side TTL/collapse key. */
    @Query("SELECT * FROM linkedin_notifications WHERE id = :id")
    LinkedinNotificationEntity findById(long id);
}

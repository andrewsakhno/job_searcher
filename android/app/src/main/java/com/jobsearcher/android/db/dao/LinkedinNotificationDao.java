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

    @Query("SELECT * FROM linkedin_notifications ORDER BY inserted_at DESC")
    LiveData<List<LinkedinNotificationEntity>> allLive();
}

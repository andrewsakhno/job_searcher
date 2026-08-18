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

    @Query("SELECT * FROM facebook_posts ORDER BY scraped_at DESC")
    LiveData<List<FacebookPostEntity>> allLive();
}

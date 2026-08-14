package com.jobsearcher.android.db.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import com.jobsearcher.android.db.entity.LinkedinReadyDraftEntity;

import java.util.List;

@Dao
public interface LinkedinReadyDraftDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insertAll(List<LinkedinReadyDraftEntity> entries);

    @Query("DELETE FROM linkedin_ready_drafts")
    void deleteAll();

    @Query("SELECT * FROM linkedin_ready_drafts ORDER BY inserted_at DESC")
    LiveData<List<LinkedinReadyDraftEntity>> allLive();

    @Query("SELECT * FROM linkedin_ready_drafts WHERE id = :id")
    LinkedinReadyDraftEntity findById(long id);
}

package com.jobsearcher.android.db.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import com.jobsearcher.android.db.entity.EmailMatchEntity;

import java.util.List;

@Dao
public interface EmailMatchDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insertAll(List<EmailMatchEntity> entries);

    @Query("DELETE FROM email_matches")
    void deleteAll();

    @Query("SELECT * FROM email_matches ORDER BY received_at DESC")
    LiveData<List<EmailMatchEntity>> allLive();

    @Query("SELECT * FROM email_matches WHERE job_id = :jobId ORDER BY received_at DESC")
    List<EmailMatchEntity> findByJobId(String jobId);
}

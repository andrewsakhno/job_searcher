package com.jobsearcher.android.db.dao;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.Query;

import com.jobsearcher.android.db.entity.PendingKbInterviewEntity;

import java.util.List;

@Dao
public interface PendingKbInterviewDao {

    @Insert
    void insert(PendingKbInterviewEntity entry);

    @Query("SELECT * FROM pending_kb_interviews ORDER BY id ASC")
    List<PendingKbInterviewEntity> findAll();

    @Query("DELETE FROM pending_kb_interviews WHERE id IN (:ids)")
    void deleteByIds(List<Long> ids);
}

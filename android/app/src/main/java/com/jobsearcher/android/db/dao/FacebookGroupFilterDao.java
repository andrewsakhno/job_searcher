package com.jobsearcher.android.db.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import com.jobsearcher.android.db.entity.FacebookGroupFilterEntity;

import java.util.List;

@Dao
public interface FacebookGroupFilterDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsert(FacebookGroupFilterEntity entry);

    @Query("DELETE FROM facebook_group_filters WHERE id = :id")
    void delete(long id);

    @Query("SELECT * FROM facebook_group_filters ORDER BY filter_type, value")
    LiveData<List<FacebookGroupFilterEntity>> allLive();
}

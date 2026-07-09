package com.jobsearcher.android.db.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import com.jobsearcher.android.db.entity.FilterEntryEntity;

import java.util.List;

@Dao
public interface FilterEntryDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsertAll(List<FilterEntryEntity> entries);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsert(FilterEntryEntity entry);

    @Query("DELETE FROM filter_entries WHERE filter_type = :filterType AND value = :value")
    void delete(String filterType, String value);

    @Query("SELECT * FROM filter_entries ORDER BY filter_type, value")
    LiveData<List<FilterEntryEntity>> allLive();

    @Query("SELECT * FROM filter_entries ORDER BY filter_type, value")
    List<FilterEntryEntity> all();

    @Query("SELECT * FROM filter_entries WHERE pending_add = 1 OR pending_remove = 1")
    List<FilterEntryEntity> findPending();

    @Query("DELETE FROM filter_entries")
    void deleteAll();

    @Query("DELETE FROM filter_entries WHERE pending_remove = 1")
    void deletePendingRemoves();
}

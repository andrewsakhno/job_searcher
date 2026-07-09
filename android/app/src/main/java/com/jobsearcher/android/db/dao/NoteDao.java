package com.jobsearcher.android.db.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Update;

import com.jobsearcher.android.db.entity.NoteEntity;

import java.util.List;

@Dao
public interface NoteDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    long insert(NoteEntity note);

    @Update
    void update(NoteEntity note);

    @Query("SELECT * FROM notes WHERE pending_delete = 0 ORDER BY created_at DESC")
    LiveData<List<NoteEntity>> allActiveLive();

    @Query("SELECT * FROM notes WHERE pending_delete = 0 ORDER BY created_at DESC")
    List<NoteEntity> allActive();

    @Query("SELECT * FROM notes WHERE pending_upsert = 1 OR pending_delete = 1")
    List<NoteEntity> findPending();

    @Query("SELECT * FROM notes WHERE android_id = :androidId LIMIT 1")
    NoteEntity findByAndroidId(String androidId);

    @Query("SELECT * FROM notes WHERE webapp_id = :webappId LIMIT 1")
    NoteEntity findByWebappId(long webappId);

    @Query("DELETE FROM notes WHERE local_id = :localId")
    void deleteByLocalId(long localId);

    @Query("DELETE FROM notes")
    void deleteAll();

    @Query("UPDATE notes SET pending_upsert = 0, pending_delete = 0 WHERE local_id = :localId")
    void clearPending(long localId);

    @Query("UPDATE notes SET webapp_id = :webappId WHERE android_id = :androidId")
    void assignWebappId(String androidId, long webappId);
}

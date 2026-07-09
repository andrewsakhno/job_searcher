package com.jobsearcher.android.db.entity;

import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

@Entity(tableName = "notes")
public class NoteEntity {

    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "local_id")
    public long localId;

    @ColumnInfo(name = "webapp_id")
    public Long webappId;

    @ColumnInfo(name = "android_id")
    public String androidId;

    public String text;
    public Integer width;
    public Integer height;

    @ColumnInfo(name = "created_at")
    public String createdAt;

    @ColumnInfo(name = "updated_at")
    public String updatedAt;

    @ColumnInfo(name = "pending_upsert")
    public boolean pendingUpsert;

    @ColumnInfo(name = "pending_delete")
    public boolean pendingDelete;
}

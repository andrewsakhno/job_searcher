package com.jobsearcher.android.db.entity;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

/** Uuid of an already-applied inbox record, kept for a retention window so a late duplicate is ignored. */
@Entity(tableName = "sync_processed")
public class ProcessedRecordEntity {

    @PrimaryKey
    @NonNull
    public String uuid = "";

    @ColumnInfo(name = "processed_at")
    public long processedAt;
}

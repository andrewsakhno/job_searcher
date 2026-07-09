package com.jobsearcher.android.db.entity;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;

@Entity(tableName = "filter_entries", primaryKeys = {"filter_type", "value"})
public class FilterEntryEntity {

    @NonNull
    @ColumnInfo(name = "filter_type")
    public String filterType = "";

    @NonNull
    public String value = "";
    public boolean preferred;

    @ColumnInfo(name = "added_at")
    public String addedAt;

    @ColumnInfo(name = "pending_add")
    public boolean pendingAdd;

    @ColumnInfo(name = "pending_remove")
    public boolean pendingRemove;
}

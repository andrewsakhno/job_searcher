package com.jobsearcher.android.db.entity;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

/**
 * A record received from the webapp and acked, waiting for the offline inbox processor. {@code uuid}
 * is unique, so a record re-sent after a lost ack is stored at most once.
 */
@Entity(tableName = "sync_inbox", indices = {
    @Index(value = "uuid", unique = true),
    @Index(value = {"entity", "entity_key"})
})
public class InboxRecordEntity {

    @PrimaryKey(autoGenerate = true)
    public long seq;

    @NonNull
    public String uuid = "";

    public String entity;

    @ColumnInfo(name = "entity_key")
    public String entityKey;

    public String kind;

    public long ts;

    public String payload;

    /** Failed apply attempts; a record that keeps failing is discarded so it can't block the queue. */
    public int attempts;
}

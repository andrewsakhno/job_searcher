package com.jobsearcher.android.db.entity;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

/**
 * A local change waiting to be delivered to the webapp. Created in the same transaction as the
 * change itself (see the {@code @Transaction} writers in the DAOs) and deleted only once the webapp
 * has acked it; nothing is kept after that. {@code payload} is a JSON object of the changed fields.
 */
@Entity(tableName = "sync_outbox", indices = {
    @Index(value = "uuid", unique = true),
    @Index(value = {"entity", "entity_key"})
})
public class OutboxRecordEntity {

    @PrimaryKey(autoGenerate = true)
    public long seq;

    @NonNull
    public String uuid = "";

    public String entity;

    @ColumnInfo(name = "entity_key")
    public String entityKey;

    public String kind;

    /** Epoch millis on the webapp's clock (see SyncClock). */
    public long ts;

    public String payload;
}

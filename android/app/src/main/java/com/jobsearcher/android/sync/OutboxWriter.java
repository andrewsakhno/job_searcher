package com.jobsearcher.android.sync;

import com.google.gson.JsonObject;
import com.jobsearcher.android.db.entity.OutboxRecordEntity;

import java.util.UUID;

/** Builds outbox records; callers insert them in the same DB transaction as the local change. */
public final class OutboxWriter {

    public static final String KIND_FULL = "FULL";
    public static final String KIND_PARTIAL = "PARTIAL";
    public static final String KIND_DELETE = "DELETE";

    private OutboxWriter() {}

    /** A PARTIAL record setting one boolean flag to true. */
    public static OutboxRecordEntity flag(String entity, String key, String field) {
        JsonObject f = new JsonObject();
        f.addProperty(field, true);
        return partial(entity, key, f);
    }

    /** A PARTIAL record carrying just the fields the user changed, stamped with the synced clock. */
    public static OutboxRecordEntity partial(String entity, String key, JsonObject fields) {
        OutboxRecordEntity r = new OutboxRecordEntity();
        r.uuid = UUID.randomUUID().toString();
        r.entity = entity;
        r.entityKey = key;
        r.kind = KIND_PARTIAL;
        r.ts = SyncClock.now();
        r.payload = fields.toString();
        return r;
    }
}

package com.jobsearcher.android.sync;

import com.google.gson.JsonObject;
import com.jobsearcher.android.db.AppDatabase;

import java.util.Map;

/**
 * Applies conflict-filtered server fields to one local entity type. A new synced entity means a new
 * applier — the inbox processor itself stays untouched.
 */
public interface EntityApplier {

    /** Wire name of the entity, matching the webapp's adapter. */
    String entity();

    /** Fields that follow another field's conflict decision, e.g. {@code markedAt -> marked}. */
    default Map<String, String> companionFields() {
        return Map.of();
    }

    /**
     * Applies {@code fields} to the row for {@code key}. {@code full} means the record was a complete
     * snapshot, so a missing row may be created; a partial for an unknown row is skipped.
     *
     * @return true if a new row was created
     */
    boolean apply(AppDatabase db, String key, JsonObject fields, boolean full);

    /** The server no longer has this row. */
    void delete(AppDatabase db, String key);
}

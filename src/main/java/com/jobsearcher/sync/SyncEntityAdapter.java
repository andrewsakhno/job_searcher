package com.jobsearcher.sync;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Plugs one synced entity type into the generic outbox/inbox machinery. Adding a new synced entity
 * means adding an adapter — nothing in the exchange, materializer or inbox processor changes.
 */
public interface SyncEntityAdapter {

    /** Wire name of the entity, e.g. {@code "vacancy"}. */
    String entity();

    /** Backing table, tracked by a change-capturing trigger. */
    String table();

    /** Column holding the entity key (stringified on the wire). */
    String keyColumn();

    /** Columns whose change should be synced; updates touching none of them are ignored by the trigger. */
    Set<String> syncedColumns();

    /** Wire fields a changed column maps to; empty if the column carries nothing the device needs. */
    Set<String> fieldsForColumn(String column);

    /** Every wire field of a full snapshot. */
    Set<String> allFields();

    /** Wire fields the device may write back (anything else in an incoming record is ignored). */
    Set<String> deviceWritableFields();

    /** Fields that only make sense together with another field and follow its conflict decision, e.g. {@code markedAt -> marked}. */
    default Map<String, String> companionFields() {
        return Map.of();
    }

    /** Current state of {@code key} restricted to {@code fields} (null = all), or empty if the row is gone or no longer visible to devices. */
    Optional<Map<String, Object>> snapshot(String key, Set<String> fields);

    /** Snapshots for many keys at once; adapters override when a bulk read is cheaper than N single reads. */
    default Map<String, Map<String, Object>> snapshots(Collection<String> keys) {
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        for (String key : keys) {
            snapshot(key, null).ifPresent(s -> result.put(key, s));
        }
        return result;
    }

    /** Keys a device should currently hold, narrowed by the reconcile params. */
    List<String> visibleKeys(Map<String, String> params);

    /** Applies device-originated, already conflict-filtered fields. */
    void applyIncoming(String key, Map<String, Object> fields);
}

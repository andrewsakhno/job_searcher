package com.jobsearcher.sync;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Installs the database-level change capture behind the outbox: one generic trigger function plus a
 * trigger per {@link SyncEntityAdapter} table writing a row into {@code sync_dirty} in the SAME
 * transaction as the change. Because it lives in the database, every writer is covered — Hibernate,
 * bulk {@code @Modifying} queries, raw SQL — with no per-call-site annotation to forget. The actual
 * outbox records are built lazily from the committed row state (see {@link SyncOutboxMaterializer}),
 * so a burst of updates to one row costs one record carrying the latest values.
 *
 * <p>Changes made while applying a peer's record are tagged {@code origin = 'peer'} through the
 * transaction-local {@code sync.origin} setting; they still flow back as an echo (the device
 * converges on the server's decision) but never count as a competing local edit.
 */
@Component
public class SyncChangeTracker {

    private static final Logger log = LoggerFactory.getLogger(SyncChangeTracker.class);

    private final JdbcTemplate jdbc;
    private final List<SyncEntityAdapter> adapters;

    public SyncChangeTracker(JdbcTemplate jdbc, List<SyncEntityAdapter> adapters) {
        this.jdbc = jdbc;
        this.adapters = adapters;
    }

    @EventListener(ApplicationReadyEvent.class)
    void install() {
        try {
            jdbc.execute("""
                    CREATE TABLE IF NOT EXISTS sync_dirty (
                        seq bigserial PRIMARY KEY,
                        entity text NOT NULL,
                        entity_key text NOT NULL,
                        cols text[] NOT NULL,
                        ts timestamptz NOT NULL DEFAULT clock_timestamp(),
                        origin text
                    )
                    """);
            jdbc.execute("CREATE INDEX IF NOT EXISTS ix_sync_dirty_entity_key ON sync_dirty(entity, entity_key)");
            jdbc.execute("""
                    CREATE OR REPLACE FUNCTION sync_track_change() RETURNS trigger AS $$
                    DECLARE
                        entity_name text := TG_ARGV[0];
                        key_col text := TG_ARGV[1];
                        allowed text[] := string_to_array(TG_ARGV[2], ',');
                        row_origin text := nullif(current_setting('sync.origin', true), '');
                        changed text[];
                    BEGIN
                        IF TG_OP = 'DELETE' THEN
                            INSERT INTO sync_dirty(entity, entity_key, cols, origin)
                            VALUES (entity_name, to_jsonb(OLD) ->> key_col, ARRAY['!delete'], row_origin);
                            RETURN OLD;
                        END IF;
                        IF TG_OP = 'INSERT' THEN
                            INSERT INTO sync_dirty(entity, entity_key, cols, origin)
                            VALUES (entity_name, to_jsonb(NEW) ->> key_col, ARRAY['*'], row_origin);
                            RETURN NEW;
                        END IF;
                        SELECT array_agg(n.key) INTO changed
                          FROM jsonb_each(to_jsonb(NEW)) n
                          JOIN jsonb_each(to_jsonb(OLD)) o ON o.key = n.key
                         WHERE n.value IS DISTINCT FROM o.value AND n.key = ANY(allowed);
                        IF changed IS NOT NULL THEN
                            INSERT INTO sync_dirty(entity, entity_key, cols, origin)
                            VALUES (entity_name, to_jsonb(NEW) ->> key_col, changed, row_origin);
                        END IF;
                        RETURN NEW;
                    END;
                    $$ LANGUAGE plpgsql
                    """);
            for (SyncEntityAdapter adapter : adapters) {
                String trigger = "trg_sync_track_" + adapter.entity();
                String allowed = adapter.syncedColumns().stream().sorted().collect(Collectors.joining(","));
                jdbc.execute("DROP TRIGGER IF EXISTS " + trigger + " ON " + adapter.table());
                jdbc.execute("CREATE TRIGGER " + trigger
                        + " AFTER INSERT OR UPDATE OR DELETE ON " + adapter.table()
                        + " FOR EACH ROW EXECUTE FUNCTION sync_track_change('"
                        + adapter.entity() + "','" + adapter.keyColumn() + "','" + allowed + "')");
            }
        } catch (Exception e) {
            log.warn("SyncChangeTracker: could not install change-capture triggers: {}", e.getMessage());
        }
    }
}

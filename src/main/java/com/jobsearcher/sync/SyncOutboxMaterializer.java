package com.jobsearcher.sync;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Array;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Turns captured changes ({@code sync_dirty}) and reconcile requests into {@link SyncOutboxEntry}
 * rows for a peer. A record is built from the row's committed state at this moment, so several
 * changes to one row between exchanges collapse into a single record with the latest values.
 */
@Component
public class SyncOutboxMaterializer {

    private static final int DIRTY_CHUNK = 5000;

    private final JdbcTemplate jdbc;
    private final SyncOutboxRepository outbox;
    private final Map<String, SyncEntityAdapter> adapters = new HashMap<>();
    private final ObjectMapper mapper = new ObjectMapper();

    public SyncOutboxMaterializer(JdbcTemplate jdbc, SyncOutboxRepository outbox, List<SyncEntityAdapter> adapterList) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        adapterList.forEach(a -> adapters.put(a.entity(), a));
    }

    public SyncEntityAdapter adapter(String entity) {
        return adapters.get(entity);
    }

    /** All captured changes of one (entity, key, origin) within a chunk, folded together. */
    private static final class DirtyGroup {
        final String entity;
        final String key;
        final String origin;
        final Set<String> cols = new HashSet<>();
        final List<Long> seqs = new ArrayList<>();
        long ts;

        DirtyGroup(String entity, String key, String origin) {
            this.entity = entity;
            this.key = key;
            this.origin = origin;
        }
    }

    /** Moves every captured change into the peer's outbox. Must run inside the caller's transaction. */
    public void materializeDirty(String peer) {
        while (true) {
            Map<String, DirtyGroup> groups = new LinkedHashMap<>();
            jdbc.query("SELECT seq, entity, entity_key, cols, ts, origin FROM sync_dirty ORDER BY seq LIMIT ?", rs -> {
                String entity = rs.getString("entity");
                String key = rs.getString("entity_key");
                String origin = rs.getString("origin");
                Array colsArray = rs.getArray("cols");
                String[] cols = colsArray != null ? (String[]) colsArray.getArray() : new String[0];
                long ts = rs.getTimestamp("ts").getTime();
                long seq = rs.getLong("seq");
                String groupKey = entity + "\u0000" + key + "\u0000" + Objects.toString(origin, "");
                DirtyGroup g = groups.computeIfAbsent(groupKey, k -> new DirtyGroup(entity, key, origin));
                g.cols.addAll(List.of(cols));
                g.seqs.add(seq);
                g.ts = Math.max(g.ts, ts);
            }, DIRTY_CHUNK);
            if (groups.isEmpty()) return;

            for (DirtyGroup g : groups.values()) {
                SyncEntityAdapter adapter = adapters.get(g.entity);
                if (adapter != null) {
                    enqueueFromDirty(peer, adapter, g);
                }
            }
            List<Long> allSeqs = new ArrayList<>();
            groups.values().forEach(g -> allSeqs.addAll(g.seqs));
            jdbc.batchUpdate("DELETE FROM sync_dirty WHERE seq = ?", allSeqs, 1000,
                    (ps, seq) -> ps.setLong(1, seq));
            if (allSeqs.size() < DIRTY_CHUNK) return;
        }
    }

    private void enqueueFromDirty(String peer, SyncEntityAdapter adapter, DirtyGroup g) {
        boolean full = g.cols.contains("*");
        Set<String> fields = null;
        if (!full) {
            fields = new HashSet<>();
            for (String col : g.cols) fields.addAll(adapter.fieldsForColumn(col));
            if (fields.isEmpty() && !g.cols.contains("!delete")) return;
        }
        var snapshot = adapter.snapshot(g.key, fields);
        if (snapshot.isEmpty()) {
            add(peer, adapter.entity(), g.key, SyncKind.DELETE, g.ts, Map.of(), g.origin);
        } else {
            add(peer, adapter.entity(), g.key, full ? SyncKind.FULL : SyncKind.PARTIAL, g.ts, snapshot.get(), g.origin);
        }
    }

    /**
     * Answers a device's reconcile: FULL records for visible keys it lacks or only holds incompletely,
     * DELETE records for keys it holds that no longer exist. Keys already queued as FULL are skipped
     * so repeated pull-to-refresh doesn't pile up duplicates.
     */
    public void enqueueReconcile(String peer, String entity, Set<String> have, Set<String> stale, Map<String, String> params, long now) {
        SyncEntityAdapter adapter = adapters.get(entity);
        if (adapter == null) return;

        Set<String> visible = new HashSet<>(adapter.visibleKeys(params));
        Set<String> alreadyQueued = new HashSet<>(outbox.findPendingFullKeys(peer, entity));

        Set<String> needFull = new HashSet<>(visible);
        needFull.removeAll(have);
        needFull.removeAll(alreadyQueued);
        if (!needFull.isEmpty()) {
            adapter.snapshots(needFull).forEach((key, snap) -> add(peer, entity, key, SyncKind.FULL, now, snap, null));
        }

        Set<String> held = new HashSet<>(have);
        held.addAll(stale);
        held.removeAll(visible);
        for (String key : held) {
            add(peer, entity, key, SyncKind.DELETE, now, Map.of(), null);
        }
    }

    // Plain JDBC rather than outbox.save(): a reconcile can queue tens of thousands of records in one
    // transaction, and keeping them all as managed JPA entities would just bloat the persistence context.
    private void add(String peer, String entity, String key, String kind, long ts, Map<String, Object> fields, String origin) {
        String payload;
        try {
            payload = mapper.writeValueAsString(fields);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot serialize sync payload for " + entity + ":" + key, ex);
        }
        jdbc.update("INSERT INTO sync_outbox(uuid, peer, entity, entity_key, kind, ts, payload, origin) VALUES (?,?,?,?,?,?,?,?)",
                UUID.randomUUID().toString(), peer, entity, key, kind, ts, payload, origin);
    }
}

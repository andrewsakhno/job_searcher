package com.jobsearcher.sync;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Array;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Offline half of the sync: drains the inbox one entity key at a time, newest arrival first (LIFO),
 * each key in its own transaction. All pending records for the key are folded per field (newest
 * timestamp wins, which also drops anything an older record would have overwritten), then every
 * field is checked against the server's own not-yet-delivered edits and skipped if one of those is
 * newer or equal (the server wins ties).
 */
@Component
public class SyncInboxProcessor {

    private static final Logger log = LoggerFactory.getLogger(SyncInboxProcessor.class);

    private static final int GROUPS_PER_TICK = 200;
    private static final int MAX_ATTEMPTS = 3;
    private static final int PROCESSED_RETENTION_DAYS = 7;

    private final SyncInboxRepository inbox;
    private final SyncOutboxRepository outbox;
    private final SyncProcessedRepository processed;
    private final SyncOutboxMaterializer materializer;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final TransactionTemplate txNew;
    private final ObjectMapper mapper = new ObjectMapper();

    public SyncInboxProcessor(SyncInboxRepository inbox, SyncOutboxRepository outbox,
                              SyncProcessedRepository processed, SyncOutboxMaterializer materializer,
                              JdbcTemplate jdbc, PlatformTransactionManager txManager) {
        this.inbox = inbox;
        this.outbox = outbox;
        this.processed = processed;
        this.materializer = materializer;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
        this.txNew = new TransactionTemplate(txManager);
        this.txNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Scheduled(fixedDelay = 2000)
    public void tick() {
        for (int i = 0; i < GROUPS_PER_TICK; i++) {
            if (!processNext()) return;
        }
    }

    @Scheduled(cron = "0 30 4 * * *")
    public void purgeProcessedIds() {
        tx.executeWithoutResult(s -> processed.deleteOlderThan(LocalDateTime.now().minusDays(PROCESSED_RETENTION_DAYS)));
    }

    /** Processes the entity key of the newest inbox record. Returns false when the inbox is empty. */
    boolean processNext() {
        Optional<SyncInboxEntry> newest = tx.execute(s -> inbox.findFirstByOrderBySeqDesc());
        if (newest == null || newest.isEmpty()) return false;
        String entity = newest.get().getEntity();
        String key = newest.get().getEntityKey();
        try {
            tx.executeWithoutResult(s -> processKey(entity, key));
        } catch (Exception e) {
            log.warn("Sync inbox: failed to apply {}:{}: {}", entity, key, e.toString());
            txNew.executeWithoutResult(s -> recordFailure(entity, key));
        }
        return true;
    }

    private void processKey(String entity, String key) {
        List<SyncInboxEntry> rows = new ArrayList<>(inbox.findByEntityAndEntityKey(entity, key));
        if (rows.isEmpty()) return;
        SyncEntityAdapter adapter = materializer.adapter(entity);
        if (adapter != null) {
            Map<String, Object> toApply = resolve(adapter, key, rows);
            if (!toApply.isEmpty()) {
                // Tags the changes made below as "applied from a peer" for the change-capture trigger.
                jdbc.query("SELECT set_config('sync.origin', 'peer', true)", rs -> { });
                adapter.applyIncoming(key, toApply);
            }
        }
        LocalDateTime now = LocalDateTime.now();
        for (SyncInboxEntry r : rows) processed.save(new SyncProcessedId(r.getUuid(), now));
        inbox.deleteAll(rows);
    }

    /** Folds the rows per field (newest ts wins), then drops fields the server itself changed more recently. */
    private Map<String, Object> resolve(SyncEntityAdapter adapter, String key, List<SyncInboxEntry> rows) {
        rows.sort(Comparator.comparingLong(SyncInboxEntry::getTs).thenComparingLong(SyncInboxEntry::getSeq));
        Map<String, Object> values = new LinkedHashMap<>();
        Map<String, Long> valueTs = new HashMap<>();
        for (SyncInboxEntry row : rows) {
            if (SyncKind.DELETE.equals(row.getKind())) continue; // devices never delete server rows
            for (Map.Entry<String, Object> f : readJson(row.getPayload()).entrySet()) {
                if (!adapter.deviceWritableFields().contains(f.getKey())) continue;
                values.put(f.getKey(), f.getValue());
                valueTs.put(f.getKey(), row.getTs());
            }
        }

        Map<String, Long> ownTs = serverPendingEdits(adapter, key);
        Map<String, String> companions = adapter.companionFields();
        Map<String, Object> accepted = new LinkedHashMap<>();
        for (Map.Entry<String, Object> f : values.entrySet()) {
            String governing = companions.getOrDefault(f.getKey(), f.getKey());
            Long own = ownTs.get(governing);
            if (own != null && own >= valueTs.get(f.getKey())) continue;
            accepted.put(f.getKey(), f.getValue());
        }
        return accepted;
    }

    /** Wire field -> timestamp of the server's own newest undelivered edit (peer-origin echoes excluded). */
    private Map<String, Long> serverPendingEdits(SyncEntityAdapter adapter, String key) {
        Map<String, Long> own = new HashMap<>();
        jdbc.query("SELECT cols, ts FROM sync_dirty WHERE entity = ? AND entity_key = ? AND origin IS NULL", rs -> {
            Array cols = rs.getArray("cols");
            long ts = rs.getTimestamp("ts").getTime();
            if (cols == null) return;
            for (String col : (String[]) cols.getArray()) {
                Set<String> fields = "*".equals(col) ? adapter.allFields() : adapter.fieldsForColumn(col);
                for (String f : fields) own.merge(f, ts, Math::max);
            }
        }, adapter.entity(), key);
        for (SyncOutboxEntry o : outbox.findByEntityAndEntityKeyAndOriginIsNull(adapter.entity(), key)) {
            if (SyncKind.DELETE.equals(o.getKind())) continue;
            for (String f : readJson(o.getPayload()).keySet()) own.merge(f, o.getTs(), Math::max);
        }
        return own;
    }

    private void recordFailure(String entity, String key) {
        List<SyncInboxEntry> rows = inbox.findByEntityAndEntityKey(entity, key);
        List<SyncInboxEntry> dead = new ArrayList<>();
        for (SyncInboxEntry r : rows) {
            r.setAttempts(r.getAttempts() + 1);
            if (r.getAttempts() >= MAX_ATTEMPTS) dead.add(r);
        }
        if (!dead.isEmpty()) {
            log.error("Sync inbox: discarding {} record(s) for {}:{} after {} failed attempts", dead.size(), entity, key, MAX_ATTEMPTS);
            inbox.deleteAll(dead);
        }
        inbox.saveAll(rows.stream().filter(r -> !dead.contains(r)).toList());
    }

    private Map<String, Object> readJson(String json) {
        if (json == null || json.isBlank()) return new LinkedHashMap<>();
        try {
            return mapper.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (Exception ex) {
            throw new IllegalStateException("Cannot parse sync payload", ex);
        }
    }
}

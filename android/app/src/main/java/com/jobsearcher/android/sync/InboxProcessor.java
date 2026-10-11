package com.jobsearcher.android.sync;

import android.content.Context;
import android.util.Log;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.jobsearcher.android.db.AppDatabase;
import com.jobsearcher.android.db.dao.SyncQueueDao;
import com.jobsearcher.android.db.entity.InboxRecordEntity;
import com.jobsearcher.android.db.entity.OutboxRecordEntity;
import com.jobsearcher.android.db.entity.ProcessedRecordEntity;
import com.jobsearcher.android.db.entity.VacancyEntity;
import com.jobsearcher.android.ui.BackgroundPriorityExecutors;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Offline half of the sync: drains the inbox on a single background-priority thread, newest arrival
 * first (LIFO), one entity key at a time. All pending records for a key are folded per field (the
 * newest timestamp wins, which also discards anything an older record would have overwritten), then
 * each field is checked against the device's own not-yet-delivered edits for that key: a newer local
 * edit keeps its value and its outbox record, while an older one is dropped from the outbox because
 * the server's value supersedes it. Ties go to the server.
 */
public class InboxProcessor {

    private static final String TAG = "InboxProcessor";

    private static final int KEYS_PER_TRANSACTION = 100;
    private static final int MAX_ATTEMPTS = 3;
    private static final long PROCESSED_RETENTION_MS = 7L * 24 * 60 * 60 * 1000;
    // Pause between transactions so list screens observing these tables aren't re-queried back to back.
    private static final long BATCH_PAUSE_MS = 120;

    private static final ExecutorService EXECUTOR = BackgroundPriorityExecutors.newSingleThread("sync-inbox");
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static final MutableLiveData<Integer> PENDING = new MutableLiveData<>(0);

    /** Receives vacancies created while draining (for the "new vacancies" notification). */
    public interface Listener {
        void onVacanciesCreated(List<VacancyEntity> created);
    }

    /** Number of inbox records still waiting; drives the "processing" status text. */
    public static LiveData<Integer> pending() {
        return PENDING;
    }

    /** True when no drain is running and the inbox is empty. */
    static boolean isIdle(Context context) {
        return !RUNNING.get() && AppDatabase.get(context).syncQueueDao().inboxCount() == 0;
    }

    /** Starts a drain unless one is already running (it will pick up whatever was added meanwhile). */
    public static void requestDrain(Context context, Listener listener) {
        if (!RUNNING.compareAndSet(false, true)) return;
        Context app = context.getApplicationContext();
        InboxDrainWorker.ensureScheduled(app);
        EXECUTOR.execute(() -> {
            try {
                AppDatabase db = AppDatabase.get(app);
                new InboxProcessor(db).drain(listener);
            } catch (Exception e) {
                Log.e(TAG, "Inbox drain failed", e);
            } finally {
                RUNNING.set(false);
            }
            // Records stored after the drain saw an empty inbox but before RUNNING cleared would be stranded.
            if (AppDatabase.get(app).syncQueueDao().inboxCount() > 0) requestDrain(app, listener);
        });
    }

    private final AppDatabase db;
    private final SyncQueueDao queue;
    private final VacancyApplier vacancyApplier = new VacancyApplier();
    private final Map<String, EntityApplier> appliers = new HashMap<>();

    InboxProcessor(AppDatabase db) {
        this.db = db;
        this.queue = db.syncQueueDao();
        register(vacancyApplier);
        register(new FacebookPostApplier());
        register(new LinkedinPostApplier());
    }

    private void register(EntityApplier applier) {
        appliers.put(applier.entity(), applier);
    }

    void drain(Listener listener) throws InterruptedException {
        PENDING.postValue(queue.inboxCount());
        while (true) {
            Integer processed = db.runInTransaction(this::processBatch);
            PENDING.postValue(queue.inboxCount());
            if (processed == null || processed == 0) break;
            Thread.sleep(BATCH_PAUSE_MS);
        }
        queue.purgeProcessedBefore(System.currentTimeMillis() - PROCESSED_RETENTION_MS);
        List<VacancyEntity> created = vacancyApplier.takeCreated();
        if (listener != null && !created.isEmpty()) listener.onVacanciesCreated(created);
    }

    /** Processes up to {@link #KEYS_PER_TRANSACTION} entity keys inside the caller's transaction; returns how many. */
    private int processBatch() {
        int keys = 0;
        while (keys < KEYS_PER_TRANSACTION && processNewestKey()) keys++;
        return keys;
    }

    private boolean processNewestKey() {
        InboxRecordEntity newest = queue.newestInbox();
        if (newest == null) return false;
        List<InboxRecordEntity> rows = new ArrayList<>(queue.inboxFor(newest.entity, newest.entityKey));
        try {
            EntityApplier applier = appliers.get(newest.entity);
            if (applier != null) resolveAndApply(applier, newest.entityKey, rows);
            markProcessedAndRemove(rows);
        } catch (Exception e) {
            Log.w(TAG, "Failed to apply " + newest.entity + ":" + newest.entityKey, e);
            recordFailure(rows);
        }
        return true;
    }

    private void resolveAndApply(EntityApplier applier, String key, List<InboxRecordEntity> rows) {
        rows.sort(Comparator.comparingLong((InboxRecordEntity r) -> r.ts).thenComparingLong(r -> r.seq));

        Map<String, JsonElement> values = new HashMap<>();
        Map<String, Long> valueTs = new HashMap<>();
        long deleteTs = -1;
        long newestFieldTs = -1;
        boolean full = false;
        for (InboxRecordEntity row : rows) {
            if (OutboxWriter.KIND_DELETE.equals(row.kind)) {
                deleteTs = Math.max(deleteTs, row.ts);
                continue;
            }
            if (OutboxWriter.KIND_FULL.equals(row.kind)) full = true;
            for (Map.Entry<String, JsonElement> f : parse(row.payload).entrySet()) {
                values.put(f.getKey(), f.getValue());
                valueTs.put(f.getKey(), row.ts);
                newestFieldTs = Math.max(newestFieldTs, row.ts);
            }
        }

        Map<String, String> companions = applier.companionFields();
        List<OutboxRecordEntity> pending = queue.outboxFor(applier.entity(), key);
        Map<String, Long> ownTs = new HashMap<>();
        for (OutboxRecordEntity o : pending) {
            if (OutboxWriter.KIND_DELETE.equals(o.kind)) continue;
            for (String field : parse(o.payload).keySet()) {
                ownTs.merge(companions.getOrDefault(field, field), o.ts, Math::max);
            }
        }

        JsonObject accepted = new JsonObject();
        Set<String> supersededOwn = new HashSet<>();
        for (Map.Entry<String, JsonElement> f : values.entrySet()) {
            String governing = companions.getOrDefault(f.getKey(), f.getKey());
            Long own = ownTs.get(governing);
            if (own != null && own > valueTs.get(f.getKey())) continue; // local edit is newer: keep it
            accepted.add(f.getKey(), f.getValue());
            if (own != null) supersededOwn.add(governing);
        }
        if (!supersededOwn.isEmpty()) dropFromOutbox(pending, supersededOwn, companions);

        if (deleteTs >= 0 && deleteTs >= newestFieldTs) {
            applier.delete(db, key);
        } else if (accepted.size() > 0 || full) {
            applier.apply(db, key, accepted, full);
        }
    }

    /** The server's value won these fields, so the older local edits to them must not be sent. */
    private void dropFromOutbox(List<OutboxRecordEntity> pending, Set<String> fields, Map<String, String> companions) {
        for (OutboxRecordEntity o : pending) {
            if (OutboxWriter.KIND_DELETE.equals(o.kind)) continue;
            JsonObject payload = parse(o.payload);
            boolean changed = false;
            for (String field : new ArrayList<>(payload.keySet())) {
                if (fields.contains(companions.getOrDefault(field, field))) {
                    payload.remove(field);
                    changed = true;
                }
            }
            if (!changed) continue;
            if (payload.size() == 0) {
                queue.deleteOutbox(o.seq);
            } else {
                o.payload = payload.toString();
                queue.updateOutbox(o);
            }
        }
    }

    private void markProcessedAndRemove(List<InboxRecordEntity> rows) {
        long now = System.currentTimeMillis();
        List<ProcessedRecordEntity> ids = new ArrayList<>(rows.size());
        List<Long> seqs = new ArrayList<>(rows.size());
        for (InboxRecordEntity r : rows) {
            ProcessedRecordEntity p = new ProcessedRecordEntity();
            p.uuid = r.uuid;
            p.processedAt = now;
            ids.add(p);
            seqs.add(r.seq);
        }
        queue.insertProcessed(ids);
        queue.deleteInbox(seqs);
    }

    private void recordFailure(List<InboxRecordEntity> rows) {
        List<InboxRecordEntity> keep = new ArrayList<>();
        List<Long> dead = new ArrayList<>();
        for (InboxRecordEntity r : rows) {
            r.attempts++;
            if (r.attempts >= MAX_ATTEMPTS) {
                dead.add(r.seq);
            } else {
                keep.add(r);
            }
        }
        if (!dead.isEmpty()) {
            Log.e(TAG, "Discarding " + dead.size() + " inbox record(s) after " + MAX_ATTEMPTS + " failed attempts");
            queue.deleteInbox(dead);
        }
        if (!keep.isEmpty()) queue.updateInbox(keep);
    }

    private static JsonObject parse(String json) {
        if (json == null || json.isEmpty()) return new JsonObject();
        JsonElement e = JsonParser.parseString(json);
        return e.isJsonObject() ? e.getAsJsonObject() : new JsonObject();
    }
}

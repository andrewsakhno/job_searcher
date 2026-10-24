package com.jobsearcher.android.network;

import android.content.Context;
import android.util.Base64;
import android.util.Log;

import com.jobsearcher.android.cache.CvFileCache;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.jobsearcher.android.db.dao.SyncQueueDao;
import com.jobsearcher.android.db.dao.VacancyDao;
import com.jobsearcher.android.db.entity.InboxRecordEntity;
import com.jobsearcher.android.db.entity.OutboxRecordEntity;
import com.jobsearcher.android.network.model.ExchangeRequest;
import com.jobsearcher.android.network.model.ExchangeResponse;
import com.jobsearcher.android.network.model.ReconcileDto;
import com.jobsearcher.android.network.model.SyncRecordDto;
import com.jobsearcher.android.sync.FacebookPostApplier;
import com.jobsearcher.android.sync.LinkedinPostApplier;
import com.jobsearcher.android.sync.InboxProcessor;
import com.jobsearcher.android.sync.SyncClock;
import com.jobsearcher.android.sync.VacancyApplier;
import com.jobsearcher.android.db.AppDatabase;
import com.jobsearcher.android.db.entity.EmailMatchEntity;
import com.jobsearcher.android.db.entity.FacebookPostEntity;
import com.jobsearcher.android.db.entity.FilterEntryEntity;
import com.jobsearcher.android.db.entity.KnowledgeBankEntryEntity;
import com.jobsearcher.android.db.entity.LinkedinNotificationEntity;
import com.jobsearcher.android.db.entity.NoteEntity;
import com.jobsearcher.android.db.entity.PendingKbInterviewEntity;
import com.jobsearcher.android.db.entity.VacancyEntity;
import com.jobsearcher.android.network.model.EmailMatchDto;
import com.jobsearcher.android.network.model.FilterEntryDto;
import com.jobsearcher.android.network.model.GeneratedCvDto;
import com.jobsearcher.android.network.model.KnowledgeBankEntryDto;
import com.jobsearcher.android.network.model.KnowledgeBankInterviewDto;
import com.jobsearcher.android.network.model.KnowledgeBankResolutionDto;
import com.jobsearcher.android.network.model.LinkedinReadyDraftDto;
import com.jobsearcher.android.network.model.NoteDto;
import com.jobsearcher.android.network.model.SyncRequest;
import com.jobsearcher.android.network.model.SyncResponse;
import com.jobsearcher.android.network.model.VacancyDto;
import com.jobsearcher.android.R;
import com.jobsearcher.android.notifications.FcmService;
import com.jobsearcher.android.notifications.NotificationHelper;
import com.jobsearcher.android.prefs.SyncPreferences;
import com.jobsearcher.android.ui.vacancies.VacancyFilter;
import com.jobsearcher.android.util.LocaleHelper;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import retrofit2.Response;
import retrofit2.Retrofit;
import retrofit2.converter.gson.GsonConverterFactory;

public class SyncManager {

    private static final String TAG = "SyncManager";

    /** Upper bound on exchange round-trips per sync (300 server records each) so a runaway loop cannot spin forever. */
    private static final int MAX_EXCHANGE_ROUNDS = 400;
    /** SQLite caps bound variables per statement; IN (...) lists are chunked under it. */
    private static final int SQL_IN_CHUNK = 500;
    /** Caps one exchange request body; the rest of the outbox follows in the next round. */
    private static final int OUTBOX_RECORDS_PER_ROUND = 300;

    public enum SyncStatus { IDLE, SCANNING, SYNCING, SUCCESS, ERROR_NO_WEBAPP, ERROR_SYNC_FAILED }

    /** Display format for the "Synced at …" status text — the backend sends ISO_LOCAL_DATE_TIME. */
    private static final DateTimeFormatter SYNCED_AT_DISPLAY_FMT = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");

    public interface SyncListener {
        void onStatusChanged(SyncStatus status, String message);
        default void onNewVacanciesFound(int count) {}
    }

    private final Context context;
    private final SyncPreferences prefs;
    private final SubnetScanner scanner;
    private final CvFileCache cvFileCache;
    private final Executor executor = Executors.newSingleThreadExecutor();
    private SyncListener listener;

    // MainActivity, SyncWorker's periodic tick, FcmService (on push), and each of the
    // Fragments below all construct their own SyncManager with its own private executor — so
    // nothing stops, say, a push-triggered sync and the periodic WorkManager tick from running
    // syncNow() truly concurrently. Each full sync's applyResponse() commits its own
    // filter_entries/vacancies transaction, and each commit fires a separate Room LiveData
    // invalidation, forcing VacanciesFragment to redo its (synchronous, main-thread) filter+sort
    // recompute() and adapter.setFilters()'s full notifyItemRangeChanged for every overlapping
    // sync — observed as several seconds of dropped frames right after sync completes. A plain
    // lock would only stop the *racing*, not the pile-up: queued callers would still each run a
    // full sync back-to-back, so recompute() would still fire once per queued sync. This flag
    // instead makes every SyncManager instance app-wide skip syncNow() outright while another is
    // already in flight — that in-flight sync will pick up whatever the skipped caller wanted
    // anyway, so nothing is lost, just coalesced into one recompute().
    private static final AtomicBoolean SYNC_IN_PROGRESS = new AtomicBoolean(false);

    // Local row ids of the pending_kb_interviews sent in the request currently in flight — set by
    // buildRequest() and consumed right after a successful sync to delete exactly those rows (not a
    // blanket clear, so an interview added by the candidate concurrently with this sync round-trip
    // isn't silently dropped before it's ever sent). Safe as plain instance state: this class's
    // single-thread executor guarantees buildRequest() and the post-success cleanup in syncNow()
    // never interleave with another sync attempt.
    private List<Long> pendingInterviewIdsInRequest = new ArrayList<>();

    public SyncManager(Context context) {
        this.context = context.getApplicationContext();
        this.prefs = new SyncPreferences(context);
        this.scanner = new SubnetScanner(context);
        this.cvFileCache = new CvFileCache(this.context);
    }

    public void setListener(SyncListener listener) {
        this.listener = listener;
    }

    public void startSync() {
        executor.execute(this::syncNow);
    }

    /**
     * Runs a full sync synchronously on the calling thread (must not be the main thread).
     * Returns {@code true} only if the webapp was reached and the sync succeeded; used by
     * {@link SyncWorker} to drive the adaptive backoff.
     */
    public boolean syncNow() {
        return syncNow(false);
    }

    /**
     * Same as {@link #syncNow()}; {@code reconcileVacancies} additionally sends the vacancy
     * reconcile (pull-to-refresh): the webapp answers with FULL records for vacancies the phone
     * lacks or holds incompletely, and delete records for ones it no longer has.
     */
    public boolean syncNow(boolean reconcileVacancies) {
        if (!SYNC_IN_PROGRESS.compareAndSet(false, true)) {
            Log.d(TAG, "Sync already in progress on another SyncManager instance — skipping");
            return true;
        }
        try {
            return doSyncNow(reconcileVacancies);
        } finally {
            SYNC_IN_PROGRESS.set(false);
        }
    }

    private boolean doSyncNow(boolean reconcileVacancies) {
        notifyStatus(SyncStatus.SCANNING, localized().getString(R.string.sync_status_searching));

        String host = resolveHost();

        if (host == null) {
            prefs.setWebappHost(null);
            notifyStatus(SyncStatus.ERROR_NO_WEBAPP, localized().getString(R.string.sync_status_not_found));
            return false;
        }

        prefs.setWebappHost(host);
        notifyStatus(SyncStatus.SYNCING, localized().getString(R.string.sync_status_syncing_with, host));

        try {
            SyncApiService api = buildApi(host);
            SyncRequest request = buildRequest();
            Response<SyncResponse> response = api.sync(request).execute();

            if (!response.isSuccessful() || response.body() == null) {
                notifyStatus(SyncStatus.ERROR_SYNC_FAILED,
                        localized().getString(R.string.sync_status_sync_failed_http, response.code()));
                return false;
            }

            applyResponse(response.body(), request);
            registerFcmTokenIfNeeded(api);
            // The webapp applied this request's knowledgeBankInterviews in the same round-trip that
            // just succeeded, so it's now safe to drop exactly the rows that were sent.
            if (!pendingInterviewIdsInRequest.isEmpty()) {
                AppDatabase.get(context).pendingKbInterviewDao().deleteByIds(pendingInterviewIdsInRequest);
            }
            prefs.setLastSyncAt(response.body().syncedAt);

            // Vacancies and Facebook posts: move the outboxes, then let the inbox processor apply
            // what arrived in the background. The first run after the upgrade seeds both entities.
            Set<String> reconcile = new HashSet<>();
            if (reconcileVacancies) reconcile.add(VacancyApplier.ENTITY);
            // LinkedIn posts only appear when an external model saves them, so every sync asks for what is missing.
            reconcile.add(LinkedinPostApplier.ENTITY);
            if (!prefs.isOutboxReconciled()) {
                reconcile.add(VacancyApplier.ENTITY);
                reconcile.add(FacebookPostApplier.ENTITY);
            }
            // Captured before the exchange: only rows flagged by an EARLIER sync are due for removal.
            List<String> flaggedBefore = AppDatabase.get(context).vacancyDao().getRemovedRemotelyJobIds();
            if (!exchange(api, reconcile)) {
                notifyStatus(SyncStatus.ERROR_SYNC_FAILED, localized().getString(R.string.sync_status_sync_error, "exchange failed"));
                return false;
            }
            purgeRemovedRemotely(flaggedBefore);
            if (!prefs.isOutboxReconciled()) prefs.setOutboxReconciled(true);
            notifyStatus(SyncStatus.SUCCESS,
                    localized().getString(R.string.sync_status_synced_at, formatSyncedAt(response.body().syncedAt)));
            return true;

        } catch (Exception e) {
            Log.e(TAG, "Sync error", e);
            notifyStatus(SyncStatus.ERROR_SYNC_FAILED, localized().getString(R.string.sync_status_sync_error, e.getMessage()));
            return false;
        }
    }

    /**
     * FB Groups tab's pull-to-refresh: a scoped counterpart to {@link #syncNow()} that only runs the
     * outbox exchange with a Facebook-post reconcile (the phone's held post ids and "days" window),
     * so it never touches the legacy-synced tables (notes, filters, ...) or vacancies. Pending hide/
     * delete/useful changes ride in the outbox; the webapp answers with the posts the phone lacks and
     * delete records for ones outside the window. Must not be called on the main thread.
     */
    public boolean syncFacebookPostsOnly() {
        notifyStatus(SyncStatus.SCANNING, localized().getString(R.string.sync_status_searching));

        String host = resolveHost();
        if (host == null) {
            prefs.setWebappHost(null);
            notifyStatus(SyncStatus.ERROR_NO_WEBAPP, localized().getString(R.string.sync_status_not_found));
            return false;
        }
        prefs.setWebappHost(host);
        notifyStatus(SyncStatus.SYNCING, localized().getString(R.string.sync_status_syncing_with, host));

        try {
            SyncApiService api = buildApi(host);
            // The Posts tab hosts both sources, so its pull-to-refresh reconciles Facebook and LinkedIn posts together.
            if (!exchange(api, new HashSet<>(Arrays.asList(FacebookPostApplier.ENTITY, LinkedinPostApplier.ENTITY)))) {
                notifyStatus(SyncStatus.ERROR_SYNC_FAILED, localized().getString(R.string.sync_status_sync_error, "exchange failed"));
                return false;
            }
            notifyStatus(SyncStatus.SUCCESS,
                    localized().getString(R.string.sync_status_synced_at, formatSyncedAt(
                            LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME))));
            return true;
        } catch (Exception e) {
            Log.e(TAG, "FB posts sync error", e);
            notifyStatus(SyncStatus.ERROR_SYNC_FAILED, localized().getString(R.string.sync_status_sync_error, e.getMessage()));
            return false;
        }
    }

    /**
     * Moves records between the two outboxes: sends the local outbox (plus a reconcile for
     * {@code reconcileEntities} on the first round), stores what the webapp sends into the inbox and
     * acks it on the next round, and keeps going while the webapp has more. The inbox is then drained
     * by {@link InboxProcessor} on a background thread - applying never blocks the exchange.
     */
    private boolean exchange(SyncApiService api, Set<String> reconcileEntities) throws java.io.IOException {
        AppDatabase db = AppDatabase.get(context);
        SyncQueueDao queue = db.syncQueueDao();
        List<String> toAck = new ArrayList<>();
        for (int round = 0; round < MAX_EXCHANGE_ROUNDS; round++) {
            ExchangeRequest req = new ExchangeRequest();
            req.ackedUuids = toAck;
            List<OutboxRecordEntity> outbox = queue.allOutbox();
            int sending = Math.min(outbox.size(), OUTBOX_RECORDS_PER_ROUND);
            for (int i = 0; i < sending; i++) req.records.add(toRecordDto(outbox.get(i)));
            boolean outboxRemains = outbox.size() > sending;
            if (round == 0) req.reconcile = buildReconcile(db, reconcileEntities);

            long startedAt = System.currentTimeMillis();
            Response<ExchangeResponse> response = api.exchange(req).execute();
            if (!response.isSuccessful() || response.body() == null) return false;
            ExchangeResponse body = response.body();

            SyncClock.update(prefs, body.serverTime, startedAt);
            if (body.acceptedUuids != null) {
                for (int i = 0; i < body.acceptedUuids.size(); i += SQL_IN_CHUNK) {
                    queue.deleteOutboxByUuids(body.acceptedUuids.subList(i, Math.min(body.acceptedUuids.size(), i + SQL_IN_CHUNK)));
                }
            }
            toAck = storeInInbox(db, body.records);
            InboxProcessor.requestDrain(context, this::onVacanciesCreated);

            // Done once the webapp has nothing more and our last acks have been delivered.
            if (!body.hasMore && toAck.isEmpty() && !outboxRemains) return true;
        }
        return true;
    }

    /**
     * Second stage of {@link VacancyApplier#delete}: the webapp sends a vacancy's DELETE only once
     * (trigger-captured), so without this a red "removed remotely" row would linger until a manual
     * pull-to-refresh reconcile. Rows still flagged one successful sync later are removed for good.
     */
    private void purgeRemovedRemotely(List<String> flaggedBefore) {
        if (flaggedBefore.isEmpty()) return;
        VacancyDao dao = AppDatabase.get(context).vacancyDao();
        for (int i = 0; i < flaggedBefore.size(); i += SQL_IN_CHUNK) {
            dao.deleteStillRemovedRemotely(flaggedBefore.subList(i, Math.min(flaggedBefore.size(), i + SQL_IN_CHUNK)));
        }
    }

    /** Stores received records in the inbox (a duplicate uuid is ignored) and returns every received uuid for acking. */
    private List<String> storeInInbox(AppDatabase db, List<SyncRecordDto> records) {
        List<String> uuids = new ArrayList<>();
        if (records == null || records.isEmpty()) return uuids;
        SyncQueueDao queue = db.syncQueueDao();
        Set<String> alreadyProcessed = new HashSet<>();
        List<String> all = new ArrayList<>();
        for (SyncRecordDto r : records) if (r.uuid != null) all.add(r.uuid);
        for (int i = 0; i < all.size(); i += SQL_IN_CHUNK) {
            alreadyProcessed.addAll(queue.processedAmong(all.subList(i, Math.min(all.size(), i + SQL_IN_CHUNK))));
        }
        db.runInTransaction(() -> {
            for (SyncRecordDto r : records) {
                if (r.uuid == null) continue;
                uuids.add(r.uuid);
                if (alreadyProcessed.contains(r.uuid)) continue;
                InboxRecordEntity e = new InboxRecordEntity();
                e.uuid = r.uuid;
                e.entity = r.entity;
                e.entityKey = r.key;
                e.kind = r.kind;
                e.ts = r.ts;
                e.payload = r.fields != null ? r.fields.toString() : "{}";
                queue.insertInbox(e);
            }
        });
        return uuids;
    }

    private static SyncRecordDto toRecordDto(OutboxRecordEntity o) {
        SyncRecordDto dto = new SyncRecordDto();
        dto.uuid = o.uuid;
        dto.entity = o.entity;
        dto.key = o.entityKey;
        dto.kind = o.kind;
        dto.ts = o.ts;
        dto.fields = o.payload != null ? JsonParser.parseString(o.payload).getAsJsonObject() : new JsonObject();
        return dto;
    }

    private List<ReconcileDto> buildReconcile(AppDatabase db, Set<String> entities) {
        List<ReconcileDto> out = new ArrayList<>();
        if (entities.contains(VacancyApplier.ENTITY)) {
            ReconcileDto r = new ReconcileDto();
            r.entity = VacancyApplier.ENTITY;
            r.haveKeys = db.vacancyDao().jobIdsWithServerId();
            r.staleKeys = db.vacancyDao().jobIdsWithoutServerId();
            out.add(r);
        }
        if (entities.contains(FacebookPostApplier.ENTITY)) {
            ReconcileDto r = new ReconcileDto();
            r.entity = FacebookPostApplier.ENTITY;
            for (Long id : db.facebookPostDao().allIds()) r.haveKeys.add(String.valueOf(id));
            r.params.put("days", String.valueOf(prefs.getFacebookPostsDaysFilter()));
            out.add(r);
        }
        if (entities.contains(LinkedinPostApplier.ENTITY)) {
            ReconcileDto r = new ReconcileDto();
            r.entity = LinkedinPostApplier.ENTITY;
            for (Long id : db.linkedinPostDao().allIds()) r.haveKeys.add(String.valueOf(id));
            out.add(r);
        }
        return out;
    }

    /** Notifies about vacancies the inbox processor just created - only ones discovered recently, so a bulk reconcile of old rows stays silent. */
    private void onVacanciesCreated(List<VacancyEntity> created) {
        String cutoff = LocalDateTime.now().minusDays(1).format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        List<VacancyEntity> recent = new ArrayList<>();
        for (VacancyEntity v : created) {
            if (v.discoveredAt != null && v.discoveredAt.compareTo(cutoff) >= 0) recent.add(v);
        }
        if (recent.isEmpty()) return;
        List<FilterEntryEntity> filters = AppDatabase.get(context).filterEntryDao().all();
        int visible = VacancyFilter.countVisible(recent, filters, prefs.isHideAppliedDeleted(), prefs.getVectorScoreMinFilter());
        if (visible > 0) {
            if (listener != null) listener.onNewVacanciesFound(visible);
            NotificationHelper.notifyNewVacancies(context, visible);
        }
    }

    /**
     * Piggybacks FCM token registration onto a sync round-trip that just proved the host reachable,
     * rather than {@code FcmService#onNewToken} doing its own independent LAN/Tailscale resolution —
     * best-effort, a failure here just leaves {@link SyncPreferences#isFcmTokenRegistered()} false so
     * the next successful sync retries it.
     */
    private void registerFcmTokenIfNeeded(SyncApiService api) {
        String token = prefs.getFcmToken();
        if (token == null || prefs.isFcmTokenRegistered()) return;
        try {
            java.util.Map<String, String> body = new java.util.HashMap<>();
            body.put("token", token);
            Response<Void> response = api.registerPushToken(body).execute();
            if (response.isSuccessful()) {
                prefs.setFcmTokenRegistered(true);
            }
        } catch (Exception e) {
            Log.e(TAG, "FCM token registration failed, will retry on next sync", e);
        }
    }

    /** Renders the backend's raw ISO {@code syncedAt} as "dd.MM.yyyy HH:mm"; falls back to the raw string if it doesn't parse. */
    private static String formatSyncedAt(String isoSyncedAt) {
        if (isoSyncedAt == null) return "";
        try {
            return LocalDateTime.parse(isoSyncedAt, DateTimeFormatter.ISO_LOCAL_DATE_TIME).format(SYNCED_AT_DISPLAY_FMT);
        } catch (DateTimeParseException e) {
            return isoSyncedAt;
        }
    }

    /** Wraps the stored application Context with the user's chosen app language on every call
     *  (rather than caching it once) so a language change takes effect immediately, even for
     *  background-thread callers (SyncWorker ticks) that never go through an Activity. */
    private Context localized() {
        return LocaleHelper.wrap(context, prefs.getAppLanguage());
    }

    /**
     * Finds a reachable webapp host (must not be called on the main thread): last-known-good host
     * → LAN subnet scan → user-configured Tailscale fallback (works when the phone and webapp are
     * on different networks). Returns {@code null} if nothing answers. Used by {@link #syncNow()}
     * and by the direct CV-generate / CV-match calls from the vacancies list.
     */
    public String resolveHost() {
        String host = prefs.getWebappHost();
        if (host == null || !verifyHost(host)) {
            host = scanner.findWebapp();
        }
        if (host == null) {
            String tailscaleHost = prefs.getTailscaleHost();
            if (tailscaleHost != null && verifyHost(tailscaleHost)) {
                host = tailscaleHost;
            }
        }
        return host;
    }

    /** Retrofit service bound to {@code host}'s sync port — for direct (non-sync) REST calls. */
    public SyncApiService apiFor(String host) {
        return buildApi(host);
    }

    /** Base URL for {@code host}'s sync port, e.g. for WebView/DownloadManager URLs. */
    public String baseUrlFor(String host) {
        return prefs.buildBaseUrl(host);
    }

    public enum ReloadResult { OK, NOT_FOUND, ERROR }

    /**
     * Long-press "Reload": pulls one vacancy's current state straight from the webapp (plain read,
     * no scraper refresh) and overwrites just the webapp-owned fields of its local Room row —
     * unlike a full sync's {@code upsertAll} (which REPLACEs the whole row), this preserves any
     * not-yet-synced local pending edits (pending apply/dismiss/marked) and the has_generated_cv
     * flag by updating the existing entity in place. Must not run on the main thread.
     */
    public ReloadResult reloadVacancy(String host, String jobId) {
        try {
            Response<VacancyDto> response = buildApi(host).getVacancy(jobId).execute();
            if (response.code() == 404) return ReloadResult.NOT_FOUND;
            if (!response.isSuccessful() || response.body() == null) return ReloadResult.ERROR;

            VacancyDto dto = response.body();
            AppDatabase db = AppDatabase.get(context);
            if (db.vacancyDao().findByJobId(jobId) == null) return ReloadResult.NOT_FOUND;

            // Same field-level rules as the inbox: a field with a not-yet-delivered local edit keeps
            // the local value (the webapp has not seen that edit yet), everything else is overwritten.
            JsonObject fields = new GsonBuilder().serializeNulls().create().toJsonTree(dto).getAsJsonObject();
            VacancyApplier applier = new VacancyApplier();
            Map<String, String> companions = applier.companionFields();
            for (OutboxRecordEntity pending : db.syncQueueDao().outboxFor(VacancyApplier.ENTITY, jobId)) {
                if (pending.payload == null) continue;
                for (String field : JsonParser.parseString(pending.payload).getAsJsonObject().keySet()) {
                    fields.remove(field);
                    for (Map.Entry<String, String> c : companions.entrySet()) {
                        if (c.getValue().equals(field)) fields.remove(c.getKey());
                    }
                }
            }
            applier.apply(db, jobId, fields, true);
            return ReloadResult.OK;
        } catch (Exception e) {
            Log.e(TAG, "Reload vacancy error", e);
            return ReloadResult.ERROR;
        }
    }

    private boolean verifyHost(String host) {
        try {
            SyncApiService api = buildApi(host);
            Response<java.util.Map<String, String>> resp = api.ping().execute();
            if (resp.isSuccessful() && resp.body() != null) {
                return "job-searcher".equals(resp.body().get("service"));
            }
        } catch (Exception ignored) {}
        return false;
    }

    private SyncRequest buildRequest() {
        AppDatabase db = AppDatabase.get(context);
        SyncRequest req = new SyncRequest();
        req.lastSyncAt = prefs.getLastSyncAt();
        // Vacancy status/marked/recommended changes and Facebook post actions are outbox records now
        // (see exchange()); outboxMode makes the webapp leave those entities out of this request/response.
        req.outboxMode = true;
        req.recommendedExpiryDays = prefs.getRecommendedExpiryDays();

        // Pending filter changes
        List<FilterEntryEntity> pendingFilters = db.filterEntryDao().findPending();
        req.filterAdds = new ArrayList<>();
        req.filterRemoves = new ArrayList<>();
        for (FilterEntryEntity f : pendingFilters) {
            FilterEntryDto dto = new FilterEntryDto();
            dto.filterType = f.filterType;
            dto.value = f.value;
            dto.preferred = f.preferred;
            dto.addedAt = f.addedAt;
            if (f.pendingAdd) req.filterAdds.add(dto);
            if (f.pendingRemove) req.filterRemoves.add(dto);
        }

        // Pending note changes
        List<NoteEntity> pendingNotes = db.noteDao().findPending();
        req.noteUpserts = new ArrayList<>();
        req.noteDeletes = new ArrayList<>();
        for (NoteEntity n : pendingNotes) {
            if (n.pendingDelete && n.webappId != null) {
                req.noteDeletes.add(n.webappId);
            } else if (n.pendingUpsert) {
                NoteDto dto = new NoteDto();
                dto.webappId = n.webappId;
                dto.androidId = n.androidId;
                dto.text = n.text;
                dto.width = n.width;
                dto.height = n.height;
                dto.createdAt = n.createdAt;
                dto.updatedAt = n.updatedAt;
                req.noteUpserts.add(dto);
            }
        }

        // CV PDFs already cached on disk, so the webapp only sends new/changed ones.
        req.cachedCvStamps = cvFileCache.stamps();

        // Pending AI Assistant dialogue resolutions (confirmed/skipped on-device) — resent every
        // attempt, same "resend until acked" idiom as vacancyStatusUpdates/markedUpdates above.
        req.knowledgeBankResolutions = new ArrayList<>();
        for (KnowledgeBankEntryEntity e : db.knowledgeBankEntryDao().findPendingResolutions()) {
            KnowledgeBankResolutionDto dto = new KnowledgeBankResolutionDto();
            dto.entryId = e.id;
            dto.status = e.status;
            dto.aiAssistantResult = e.aiAssistantResult;
            dto.dialogueTranscript = e.dialogueTranscript;
            req.knowledgeBankResolutions.add(dto);
        }

        // Pending "add a skill gap" captures from the CV-match Differences pills — resent until
        // acked (see the pendingInterviewIdsInRequest cleanup in syncNow()).
        req.knowledgeBankInterviews = new ArrayList<>();
        pendingInterviewIdsInRequest = new ArrayList<>();
        for (PendingKbInterviewEntity e : db.pendingKbInterviewDao().findAll()) {
            KnowledgeBankInterviewDto dto = new KnowledgeBankInterviewDto();
            dto.jobId = e.jobId;
            dto.skill = e.skill;
            dto.project = e.project;
            dto.description = e.description;
            req.knowledgeBankInterviews.add(dto);
            pendingInterviewIdsInRequest.add(e.id);
        }

        // Ids swiped away on the LinkedIn Notifications tab since the last sync — resent every
        // attempt (same "resend until it stops coming back" idiom as the lists above) until the
        // webapp starts excluding them from linkedinNotifications, at which point this table's own
        // next full replace drops the local pending_dismiss row along with everything else.
        req.linkedinNotificationDismissals = db.linkedinNotificationDao().findPendingDismissIds();

        return req;
    }

    /** Stores the CV PDFs delivered by this sync, then drops cached PDFs whose CV the webapp no longer has. */
    private void applyGeneratedCvFiles(SyncResponse resp) {
        if (resp.generatedCvs != null) {
            for (GeneratedCvDto cv : resp.generatedCvs) {
                try {
                    String name = cv.candidateName == null || cv.candidateName.isEmpty() ? "CV" : cv.candidateName;
                    cvFileCache.store(cv.jobId, cv.stamp, name, Base64.decode(cv.pdfBase64, Base64.DEFAULT));
                } catch (Exception e) {
                    Log.w(TAG, "Failed to cache CV for " + cv.jobId, e);
                }
            }
        }
        if (resp.generatedCvJobIds != null) {
            cvFileCache.retainOnly(new HashSet<>(resp.generatedCvJobIds));
        }
    }

    private void applyResponse(SyncResponse resp, SyncRequest request) {
        AppDatabase db = AppDatabase.get(context);

        prefs.setCvMatchThresholds(
            resp.cvMatchThresholdGreen, resp.cvMatchThresholdYellowLow, resp.cvMatchThresholdYellowHigh);

        // Parsed ahead of the vacancies block so the "new vacancies" count below can be checked
        // against the freshest filter state (also reused further down to replace the DB rows).
        List<FilterEntryEntity> filterEntities = resp.filterEntries != null
            ? toFilterEntities(resp.filterEntries)
            : db.filterEntryDao().all();

        // Vacancies and Facebook posts are no longer part of this response: they arrive as outbox
        // records through exchange() and are applied by InboxProcessor.

        // Generated-CV flags: full webapp-authoritative state, reapplied after the vacancy upserts
        // above (an upserted row REPLACEs with a null flag, so this pass restores/refreshes all).
        if (resp.generatedCvJobIds != null) {
            final List<String> generatedIds = resp.generatedCvJobIds;
            db.runInTransaction(() -> {
                db.vacancyDao().clearGeneratedCvFlags();
                if (!generatedIds.isEmpty()) db.vacancyDao().markGeneratedCv(generatedIds);
            });
        }

        applyGeneratedCvFiles(resp);

        // Replace filter entries with webapp's authoritative state, but preserve any
        // locally-added (pendingAdd=true) entries that this sync did not include in filterAdds
        // (i.e. they were added after buildRequest() ran). Without this, a concurrent periodic
        // sync would wipe a filter the user just added, requiring them to add it again.
        if (resp.filterEntries != null) {
            Set<String> responseKeys = new HashSet<>();
            for (FilterEntryEntity e : filterEntities) {
                responseKeys.add(e.filterType + "|" + e.value);
            }
            db.runInTransaction(() -> {
                List<FilterEntryEntity> orphaned = new ArrayList<>();
                for (FilterEntryEntity local : db.filterEntryDao().findPending()) {
                    if (local.pendingAdd
                            && !responseKeys.contains(local.filterType + "|" + local.value)) {
                        orphaned.add(local);
                    }
                }
                db.filterEntryDao().deleteAll();
                db.filterEntryDao().upsertAll(filterEntities);
                if (!orphaned.isEmpty()) db.filterEntryDao().upsertAll(orphaned);
            });
        }

        // Replace notes with webapp's authoritative state
        if (resp.notes != null) {
            db.noteDao().deleteAll();
            for (NoteDto dto : resp.notes) {
                NoteEntity e = new NoteEntity();
                e.webappId = dto.webappId;
                e.androidId = dto.androidId;
                e.text = dto.text;
                e.width = dto.width;
                e.height = dto.height;
                e.createdAt = dto.createdAt;
                e.updatedAt = dto.updatedAt;
                e.pendingUpsert = false;
                e.pendingDelete = false;
                db.noteDao().insert(e);
            }
        }

        // Replace email matches with the webapp's authoritative state (full snapshot every sync,
        // no local pending state to preserve — unlike filter entries — so a plain deleteAll +
        // insertAll in one transaction is correct).
        if (resp.emailMatches != null) {
            List<EmailMatchEntity> matchEntities = new ArrayList<>();
            for (EmailMatchDto dto : resp.emailMatches) {
                EmailMatchEntity e = new EmailMatchEntity();
                e.id = dto.id != null ? dto.id : 0L;
                e.jobId = dto.jobId;
                e.gmailMessageId = dto.gmailMessageId;
                e.senderEmail = dto.senderEmail;
                e.senderDomain = dto.senderDomain;
                e.subject = dto.subject;
                e.snippet = dto.snippet;
                e.classification = dto.classification;
                e.classificationReason = dto.classificationReason;
                e.receivedAt = dto.receivedAt;
                matchEntities.add(e);
            }
            db.runInTransaction(() -> {
                db.emailMatchDao().deleteAll();
                db.emailMatchDao().insertAll(matchEntities);
            });
        }

        // Cache Gemini credentials/prompt for the AI Assistant tab to call generateContent directly,
        // independent of the webapp being reachable afterward.
        prefs.setGeminiConfig(resp.geminiApiKey, resp.geminiModels, resp.geminiFreeApiKey, resp.geminiFreeModels,
                resp.kbDialoguePrompt, resp.kbQuizPrompt);
        applyKnowledgeBankDrafts(db, resp.knowledgeBankDrafts);
        applyLinkedinNotifications(db, resp.linkedinNotifications);
    }

    /**
     * Full webapp-authoritative snapshot, deleteAll+insertAll like email matches — backs the single
     * merged LinkedIn Notifications tab (still-pending rows render with Send/edit controls, actioned/
     * sent/dismissed rows render as read-only pills or drop out entirely). A row present locally
     * before this sync but absent now, or that just flipped {@code sent}, has been resolved (sent) or
     * dismissed on the backend since the last sync — cancel its system-tray notification, if any, so
     * it doesn't sit there forever once handled.
     */
    private void applyLinkedinNotifications(AppDatabase db, List<LinkedinReadyDraftDto> notifications) {
        if (notifications == null) return;
        List<LinkedinNotificationEntity> entities = new ArrayList<>();
        Set<Long> nowSentOrGoneCheck = new HashSet<>();
        for (LinkedinReadyDraftDto dto : notifications) {
            LinkedinNotificationEntity e = new LinkedinNotificationEntity();
            e.id = dto.id;
            e.threadId = dto.threadId;
            e.threadUrl = dto.threadUrl;
            e.contactName = dto.contactName;
            e.folder = dto.folder;
            e.replyText = dto.replyText;
            e.confident = dto.confident;
            e.insertedAt = dto.insertedAt;
            e.approvedForSend = dto.approvedForSend;
            e.sent = dto.sent;
            e.sentAt = dto.sentAt;
            e.needsAnswer = dto.needsAnswer;
            e.interpretation = dto.interpretation;
            e.cancelled = dto.cancelled;
            entities.add(e);
            if (!dto.sent) nowSentOrGoneCheck.add(dto.id);
        }
        // Rows that were still-not-sent locally before this sync — read before the transaction wipes
        // the old rows, then diffed against nowSentOrGoneCheck below to find which of them resolved.
        List<Long> previouslyNotSentIds = db.linkedinNotificationDao().findNotSentIds();
        db.runInTransaction(() -> {
            db.linkedinNotificationDao().deleteAll();
            db.linkedinNotificationDao().insertAll(entities);
        });
        for (Long previousId : previouslyNotSentIds) {
            if (!nowSentOrGoneCheck.contains(previousId)) {
                FcmService.cancelNotification(context, previousId);
            }
        }
    }

    /**
     * Merges the webapp's authoritative DRAFT queue into the local mirror, but never clobbers a row
     * the phone is actively working on: a {@code pendingResolution} row (confirmed/skipped locally,
     * not yet acked — see {@link #buildRequest}) is left untouched entirely, and a row with local,
     * not-yet-pushed {@code dialogueTranscript} progress keeps that transcript while its mirrored
     * fields (project/skill/description/...) still refresh from the webapp. A plain replace here
     * would otherwise wipe in-progress on-device dialogues on every periodic background sync tick.
     */
    private void applyKnowledgeBankDrafts(AppDatabase db, List<KnowledgeBankEntryDto> drafts) {
        if (drafts == null) return;
        // Single snapshot query instead of a findById() per incoming draft plus another per local
        // id when computing `stale` below — this loop runs once per sync, so N drafts previously
        // meant up to 2N extra SELECTs.
        java.util.Map<Long, KnowledgeBankEntryEntity> existingById = new java.util.HashMap<>();
        for (KnowledgeBankEntryEntity e : db.knowledgeBankEntryDao().getAll()) existingById.put(e.id, e);
        Set<Long> incomingIds = new HashSet<>();

        List<KnowledgeBankEntryEntity> toUpsert = new ArrayList<>();
        for (KnowledgeBankEntryDto dto : drafts) {
            if (dto.id == null) continue;
            incomingIds.add(dto.id);
            KnowledgeBankEntryEntity existing = existingById.get(dto.id);
            if (existing != null && existing.pendingResolution) {
                continue; // resolved locally, awaiting ack — don't resurrect as DRAFT
            }
            KnowledgeBankEntryEntity e = new KnowledgeBankEntryEntity();
            e.id = dto.id;
            e.project = dto.project;
            e.skill = dto.skill;
            e.description = dto.description;
            e.jobId = dto.jobId;
            e.vacancyText = dto.vacancyText;
            // Keep any further-along local transcript; only seed from the server when nothing local yet.
            e.dialogueTranscript = (existing != null && existing.dialogueTranscript != null && !existing.dialogueTranscript.isBlank())
                ? existing.dialogueTranscript : dto.dialogueTranscript;
            // Preserve the server's real status (DRAFT/IN_PROGRESS/GAP/LEARNT) instead of coalescing —
            // the AI Assistant tab needs it to tell an untrained skill gap (GAP) apart from one ready
            // for its reinforcement quiz (LEARNT). Falls back to DRAFT only if the server ever omits it.
            e.status = (dto.status != null && !dto.status.isBlank()) ? dto.status : "DRAFT";
            e.pendingResolution = false;
            toUpsert.add(e);
        }

        List<Long> stale = new ArrayList<>();
        for (java.util.Map.Entry<Long, KnowledgeBankEntryEntity> entry : existingById.entrySet()) {
            if (!incomingIds.contains(entry.getKey()) && !entry.getValue().pendingResolution) {
                stale.add(entry.getKey());
            }
        }

        db.runInTransaction(() -> {
            if (!stale.isEmpty()) db.knowledgeBankEntryDao().deleteByIds(stale);
            db.knowledgeBankEntryDao().upsertAll(toUpsert);
        });
    }

    private static List<FilterEntryEntity> toFilterEntities(List<FilterEntryDto> dtos) {
        List<FilterEntryEntity> out = new ArrayList<>();
        for (FilterEntryDto dto : dtos) {
            FilterEntryEntity e = new FilterEntryEntity();
            e.filterType = dto.filterType;
            e.value = dto.value;
            e.preferred = dto.preferred;
            e.addedAt = dto.addedAt;
            e.pendingAdd = false;
            e.pendingRemove = false;
            out.add(e);
        }
        return out;
    }

    private SyncApiService buildApi(String host) {
        // OkHttp's 10s defaults are too short for the first exchange (large reconcile key lists + big responses).
        OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build();
        return new Retrofit.Builder()
            .client(client)
            .baseUrl(prefs.buildBaseUrl(host))
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(SyncApiService.class);
    }

    private void notifyStatus(SyncStatus status, String message) {
        if (listener != null) {
            listener.onStatusChanged(status, message);
        }
        Log.d(TAG, status + ": " + message);
    }
}

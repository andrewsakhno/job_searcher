package com.jobsearcher.android.network;

import android.content.Context;
import android.util.Log;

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
import com.jobsearcher.android.network.model.FacebookPostDto;
import com.jobsearcher.android.network.model.FacebookPostsSyncRequest;
import com.jobsearcher.android.network.model.FilterEntryDto;
import com.jobsearcher.android.network.model.KnowledgeBankEntryDto;
import com.jobsearcher.android.network.model.KnowledgeBankInterviewDto;
import com.jobsearcher.android.network.model.KnowledgeBankResolutionDto;
import com.jobsearcher.android.network.model.LinkedinReadyDraftDto;
import com.jobsearcher.android.network.model.MarkedUpdateDto;
import com.jobsearcher.android.network.model.NoteDto;
import com.jobsearcher.android.network.model.SyncRequest;
import com.jobsearcher.android.network.model.SyncResponse;
import com.jobsearcher.android.network.model.VacancyDto;
import com.jobsearcher.android.network.model.VacancyStatusUpdateDto;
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
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import retrofit2.Response;
import retrofit2.Retrofit;
import retrofit2.converter.gson.GsonConverterFactory;

public class SyncManager {

    private static final String TAG = "SyncManager";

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
        if (!SYNC_IN_PROGRESS.compareAndSet(false, true)) {
            Log.d(TAG, "Sync already in progress on another SyncManager instance — skipping");
            return true;
        }
        try {
            return doSyncNow();
        } finally {
            SYNC_IN_PROGRESS.set(false);
        }
    }

    private boolean doSyncNow() {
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

            applyResponse(response.body());
            registerFcmTokenIfNeeded(api);
            // The webapp applied this request's knowledgeBankInterviews in the same round-trip that
            // just succeeded, so it's now safe to drop exactly the rows that were sent.
            if (!pendingInterviewIdsInRequest.isEmpty()) {
                AppDatabase.get(context).pendingKbInterviewDao().deleteByIds(pendingInterviewIdsInRequest);
            }
            // Only now, after the vacancies delta above was durably applied, do we consider this
            // response's jobIds confirmable — sent back as acknowledgedVacancyJobIds on the *next*
            // request, so the webapp can safely mark them android_synced_at (see SyncService).
            prefs.setPendingAckJobIds(extractJobIds(response.body().vacancies));
            prefs.setLastSyncAt(response.body().syncedAt);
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
     * FB Groups tab's pull-to-refresh: a scoped counterpart to {@link #syncNow()} that touches only
     * {@code facebook_posts} — pushes pending swipe-deletions/hidden/useful status changes (the
     * webapp applies these and, for hidden/useful, recalculates that post's relevance right there —
     * see {@code SyncService#syncFacebookPosts}) and replaces the local mirror with a fresh snapshot,
     * without running a full sync (which would also push/pull vacancies, notes, filters, etc.). Must
     * not be called on the main thread. Returns {@code true} only if the round-trip succeeded.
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
            AppDatabase db = AppDatabase.get(context);
            FacebookPostsSyncRequest request = new FacebookPostsSyncRequest();
            request.deletions = db.facebookPostDao().findPendingDeleteIds();
            request.hidden = db.facebookPostDao().findPendingHiddenIds();
            request.useful = db.facebookPostDao().findPendingUsefulIds();
            request.days = prefs.getFacebookPostsDaysFilter();
            SyncApiService api = buildApi(host);
            Response<List<FacebookPostDto>> response = api.syncFacebookPosts(request).execute();
            if (!response.isSuccessful() || response.body() == null) {
                notifyStatus(SyncStatus.ERROR_SYNC_FAILED,
                        localized().getString(R.string.sync_status_sync_failed_http, response.code()));
                return false;
            }
            applyFacebookPosts(db, response.body());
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
            VacancyEntity existing = db.vacancyDao().findByJobId(jobId);
            if (existing == null) return ReloadResult.NOT_FOUND;

            existing.title = dto.title;
            existing.company = dto.company;
            existing.locations = dto.locations != null ? String.join(", ", dto.locations) : null;
            existing.url = dto.url;
            existing.source = dto.source;
            existing.subSource = dto.subSource;
            existing.salary = dto.salary;
            existing.skills = dto.skills != null ? String.join(", ", dto.skills) : null;
            existing.discoveredAt = dto.discoveredAt;
            existing.appliedAt = dto.appliedAt;
            existing.dismissed = dto.dismissed;
            existing.recruiter = dto.recruiter;
            existing.lastModifiedAt = dto.lastModifiedAt;
            existing.duplicateOf = dto.duplicateOf;
            existing.postedAtLabel = dto.postedAtLabel;
            existing.cvMatchScore = dto.cvMatchScore;
            existing.cvMatchMatches = dto.cvMatchMatches != null ? String.join("\n", dto.cvMatchMatches) : null;
            existing.cvMatchDifferences = dto.cvMatchDifferences != null ? String.join("\n", dto.cvMatchDifferences) : null;
            existing.cvMatchComputedAt = dto.cvMatchComputedAt;
            existing.cvMatchVectorScore = dto.cvMatchVectorScore;
            existing.cvMatchVectorMissingSkills = dto.cvMatchVectorMissingSkills != null ? String.join("\n", dto.cvMatchVectorMissingSkills) : null;
            existing.cvMatchVectorComputedAt = dto.cvMatchVectorComputedAt;
            existing.marked = dto.marked;
            existing.markedAt = dto.markedAt;

            db.vacancyDao().update(existing);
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
        req.acknowledgedVacancyJobIds = new ArrayList<>(prefs.getPendingAckJobIds());

        // Pending vacancy status updates
        List<VacancyEntity> pendingVacancies = db.vacancyDao().findPendingStatusUpdates();
        req.vacancyStatusUpdates = new ArrayList<>();
        for (VacancyEntity v : pendingVacancies) {
            VacancyStatusUpdateDto dto = new VacancyStatusUpdateDto();
            dto.jobId = v.jobId;
            dto.appliedAt = v.pendingAppliedAt;
            dto.dismissed = v.pendingDismiss;
            dto.recruiter = v.pendingRecruiter;
            req.vacancyStatusUpdates.add(dto);
        }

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

        // Pending marked toggles — bidirectional (unlike apply/dismiss), so each carries its own
        // timestamp for the server to compare against its own row's markedAt ("newer wins", same
        // shape as note conflict resolution).
        req.markedUpdates = new ArrayList<>();
        for (VacancyEntity v : db.vacancyDao().findPendingMarkedUpdates()) {
            MarkedUpdateDto dto = new MarkedUpdateDto();
            dto.jobId = v.jobId;
            dto.marked = v.marked;
            dto.markedAt = v.pendingMarkedAt;
            req.markedUpdates.add(dto);
        }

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

        // Ids swiped away on the FB Groups tab since the last sync — same resend-until-acked idiom;
        // once the webapp soft-deletes the post, buildFacebookPosts stops including it and this
        // table's own next full replace drops the local pending_delete row along with everything else.
        req.facebookPostDeletions = db.facebookPostDao().findPendingDeleteIds();

        // Ids hidden/marked useful via the FB Groups pill's buttons since the last sync — same
        // resend-until-acked idiom as facebookPostDeletions above.
        req.facebookPostHidden = db.facebookPostDao().findPendingHiddenIds();
        req.facebookPostUseful = db.facebookPostDao().findPendingUsefulIds();

        // "За, дней" filter on the FB Groups tab — see SyncPreferences#getFacebookPostsDaysFilter.
        req.facebookPostsDays = prefs.getFacebookPostsDaysFilter();

        return req;
    }

    private void applyResponse(SyncResponse resp) {
        AppDatabase db = AppDatabase.get(context);

        prefs.setCvMatchThresholds(
            resp.cvMatchThresholdGreen, resp.cvMatchThresholdYellowLow, resp.cvMatchThresholdYellowHigh);

        // Parsed ahead of the vacancies block so the "new vacancies" count below can be checked
        // against the freshest filter state (also reused further down to replace the DB rows).
        List<FilterEntryEntity> filterEntities = resp.filterEntries != null
            ? toFilterEntities(resp.filterEntries)
            : db.filterEntryDao().all();

        // Apply vacancies
        int newVacanciesCount = 0;
        if (resp.vacancies != null && !resp.vacancies.isEmpty()) {
            int existingCountBeforeSync = db.vacancyDao().countAll();

            List<VacancyEntity> entities = new ArrayList<>();
            for (VacancyDto dto : resp.vacancies) {
                VacancyEntity e = new VacancyEntity();
                e.jobId = dto.jobId;
                e.title = dto.title;
                e.company = dto.company;
                e.locations = dto.locations != null ? String.join(", ", dto.locations) : null;
                e.url = dto.url;
                e.source = dto.source;
                e.subSource = dto.subSource;
                e.salary = dto.salary;
                e.skills = dto.skills != null ? String.join(", ", dto.skills) : null;
                e.discoveredAt = dto.discoveredAt;
                e.appliedAt = dto.appliedAt;
                e.dismissed = dto.dismissed;
                e.recruiter = dto.recruiter;
                e.lastModifiedAt = dto.lastModifiedAt;
                e.duplicateOf = dto.duplicateOf;
                e.postedAtLabel = dto.postedAtLabel;
                e.cvMatchScore = dto.cvMatchScore;
                e.cvMatchMatches = dto.cvMatchMatches != null ? String.join("\n", dto.cvMatchMatches) : null;
                e.cvMatchDifferences = dto.cvMatchDifferences != null ? String.join("\n", dto.cvMatchDifferences) : null;
                e.cvMatchComputedAt = dto.cvMatchComputedAt;
                e.cvMatchVectorScore = dto.cvMatchVectorScore;
                e.cvMatchVectorMissingSkills = dto.cvMatchVectorMissingSkills != null ? String.join("\n", dto.cvMatchVectorMissingSkills) : null;
                e.cvMatchVectorComputedAt = dto.cvMatchVectorComputedAt;
                e.marked = dto.marked;
                e.markedAt = dto.markedAt;
                entities.add(e);
            }

            if (existingCountBeforeSync > 0) {
                List<String> incomingIds = new ArrayList<>();
                for (VacancyDto dto : resp.vacancies) incomingIds.add(dto.jobId);
                Set<String> alreadyInDb = new HashSet<>(db.vacancyDao().findExistingJobIds(incomingIds));

                List<VacancyEntity> newEntities = new ArrayList<>();
                for (VacancyEntity e : entities) {
                    if (!alreadyInDb.contains(e.jobId)) newEntities.add(e);
                }
                // Count only vacancies that would actually show up under the current filters
                // (excluded companies/locations/titles/skills, source include-list, hide
                // applied/deleted) — matches what VacanciesFragment renders, not the raw delta.
                newVacanciesCount = VacancyFilter.countVisible(
                    newEntities, filterEntities, prefs.isHideAppliedDeleted(), prefs.getVectorScoreMinFilter());
            }

            // pdf_bytes lives in its own vacancy_pdfs table (VacancyPdfEntity), untouched by this
            // REPLACE upsert of `vacancies` — no more capture/restore dance needed to keep a
            // locally-cached CV download surviving a sync.
            db.vacancyDao().upsertAll(entities);
        }

        // Vacancies compacted on the webapp ("Compact Vacancies") since last sync — soft-delete
        // locally too (kept as a row, styled "no longer available", rather than removed outright —
        // see VacancyEntity#removedRemotely).
        if (resp.removedJobIds != null && !resp.removedJobIds.isEmpty()) {
            db.vacancyDao().markRemovedRemotely(resp.removedJobIds);
        }

        // Full-reconciliation safety net: the webapp is authoritative, so activeJobIds is the complete
        // current snapshot of every job_id it still has (not a delta like removedJobIds above). Any
        // local row whose job_id is absent from it is stale.
        //
        // Two-stage removal, not an immediate hard delete: a row missing for the first time is only
        // soft-deleted (removedRemotely, red pill — still visible, smart filters still apply, see
        // VacancyFilter#isExcluded), so a vacancy the user is mid-read on doesn't vanish out from under
        // them from a single sync blip. Only a row that was ALREADY red from a previous sync and is
        // STILL missing this sync — i.e. confirmed gone across two consecutive syncs — gets hard-deleted.
        if (resp.activeJobIds != null) {
            Set<String> stale = new HashSet<>(db.vacancyDao().getAllJobIds());
            stale.removeAll(resp.activeJobIds);
            if (!stale.isEmpty()) {
                Set<String> alreadyRemovedRemotely = new HashSet<>(db.vacancyDao().getRemovedRemotelyJobIds());
                List<String> toHardDelete = new ArrayList<>();
                List<String> toSoftDelete = new ArrayList<>();
                for (String jobId : stale) {
                    if (alreadyRemovedRemotely.contains(jobId)) {
                        toHardDelete.add(jobId);
                    } else {
                        toSoftDelete.add(jobId);
                    }
                }
                if (!toSoftDelete.isEmpty()) db.vacancyDao().markRemovedRemotely(toSoftDelete);
                if (!toHardDelete.isEmpty()) db.vacancyDao().deleteByJobIds(toHardDelete);
            }
        }

        // Generated-CV flags: full webapp-authoritative state, reapplied after the vacancy upserts
        // above (an upserted row REPLACEs with a null flag, so this pass restores/refreshes all).
        if (resp.generatedCvJobIds != null) {
            final List<String> generatedIds = resp.generatedCvJobIds;
            db.runInTransaction(() -> {
                db.vacancyDao().clearGeneratedCvFlags();
                if (!generatedIds.isEmpty()) db.vacancyDao().markGeneratedCv(generatedIds);
            });
        }

        // Clear pending vacancy flags — batched (one UPDATE ... IN (...) per kind) instead of one
        // UPDATE per row, since a user who applied/dismissed/marked several vacancies while offline
        // would otherwise turn this into that many individual write transactions right after every
        // sync response.
        List<String> statusUpdateIds = new ArrayList<>();
        for (VacancyEntity v : db.vacancyDao().findPendingStatusUpdates()) statusUpdateIds.add(v.jobId);
        if (!statusUpdateIds.isEmpty()) db.vacancyDao().clearPendingBatch(statusUpdateIds);

        List<String> markedUpdateIds = new ArrayList<>();
        for (VacancyEntity v : db.vacancyDao().findPendingMarkedUpdates()) markedUpdateIds.add(v.jobId);
        if (!markedUpdateIds.isEmpty()) db.vacancyDao().clearMarkedPendingBatch(markedUpdateIds);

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

        if (newVacanciesCount > 0) {
            final int finalCount = newVacanciesCount;
            if (listener != null) listener.onNewVacanciesFound(finalCount);
            NotificationHelper.notifyNewVacancies(context, finalCount);
        }

        // Cache Gemini credentials/prompt for the AI Assistant tab to call generateContent directly,
        // independent of the webapp being reachable afterward.
        prefs.setGeminiConfig(resp.geminiApiKey, resp.geminiModels, resp.geminiFreeApiKey, resp.geminiFreeModels,
                resp.kbDialoguePrompt, resp.kbQuizPrompt);
        applyKnowledgeBankDrafts(db, resp.knowledgeBankDrafts);
        applyLinkedinNotifications(db, resp.linkedinNotifications);
        applyFacebookPosts(db, resp.facebookPosts);
    }

    /**
     * Full webapp-authoritative snapshot of the recent-posts window, deleteAll+insertAll like email
     * matches — read-only, no local per-item state to preserve, so no diffing needed.
     */
    private void applyFacebookPosts(AppDatabase db, List<FacebookPostDto> posts) {
        if (posts == null) return;
        List<FacebookPostEntity> entities = new ArrayList<>();
        for (FacebookPostDto dto : posts) {
            FacebookPostEntity e = new FacebookPostEntity();
            e.id = dto.id != null ? dto.id : 0L;
            e.groupName = dto.groupName;
            e.groupUrl = dto.groupUrl;
            e.author = dto.author;
            e.authorUrl = dto.authorUrl;
            e.text = dto.text;
            e.postUrl = dto.postUrl;
            e.postedAtText = dto.postedAtText;
            e.scrapedAt = dto.scrapedAt;
            e.relevanceScore = dto.relevanceScore;
            e.useful = dto.useful != null && dto.useful;
            entities.add(e);
        }
        db.runInTransaction(() -> {
            db.facebookPostDao().deleteAll();
            db.facebookPostDao().insertAll(entities);
        });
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

    private static Set<String> extractJobIds(List<VacancyDto> vacancies) {
        Set<String> jobIds = new HashSet<>();
        if (vacancies != null) {
            for (VacancyDto dto : vacancies) jobIds.add(dto.jobId);
        }
        return jobIds;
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
        return new Retrofit.Builder()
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

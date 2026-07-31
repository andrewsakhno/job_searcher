package com.jobsearcher.service;

import com.jobsearcher.manager.GmailInboxMessageManager;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.UserManager;
import com.jobsearcher.model.GmailInboxMessage;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.service.mail.AbstractMailFetcher;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The inbox mirror + "Отклики" matching pipeline for {@code /applications}, in two independent modes:
 *
 * <ul>
 *   <li><strong>Lightweight refresh</strong> ({@link #refresh()}) — the original "Вся почта" tab-open
 *       behavior: list the newest ids (capped at {@code MAX_MESSAGES}), diff against
 *       {@code gmail_inbox_messages} in bulk, and insert a metadata-only stub row ({@code PENDING}) for each
 *       genuinely-new one. Bodies are filled in lazily, on row-open, by {@link GmailContentFetchQueue}. This
 *       stays exactly as it was — fast, undated, cap-bounded, triggered by its own tab-shown listener.</li>
 *   <li><strong>Full-mailbox backfill</strong> ({@link #startFullSync()}) — the new "Проверить почту"
 *       behavior: a background daemon worker (same single-thread {@code ExecutorService}/{@code @PreDestroy}
 *       idiom as {@link GmailContentFetchQueue}) that walks the <em>entire</em> mailbox page by page (Gmail's
 *       own {@code nextPageToken}, no message cap) via {@link AbstractMailFetcher#listInboxPage}, and for each
 *       page runs a metadata → conditional-body → match pipeline before moving to the next page.</li>
 * </ul>
 *
 * <p><strong>Per-page pipeline (cost-conscious, "lazy body only for company matches"):</strong> insert
 * metadata-only stubs for new ids (cheap {@code format=metadata}); then for <em>every</em> id in the page
 * (new and already-known — applied vacancies change between runs, so a previously-synced message may newly
 * qualify) run the cheap {@link ApplicationEmailMatchService#companyMatchesSender} check against the stored
 * {@code senderDomain} for each applied vacancy. Only when at least one applied vacancy's company matches do
 * we pay for a {@code format=full} body fetch (and only if the row's body isn't already usable), then call
 * {@link ApplicationEmailMatchService#matchAgainstApplied}. The vast majority of mail never gets a body fetch.
 *
 * <p>The backfill runs on a background thread rather than the HTTP request thread because a full account
 * (~thousands of messages, one Gmail round-trip each) takes far longer than any request timeout. The
 * frontend triggers it and polls {@link #getSyncStatus()} for live progress — the same enqueue → poll shape
 * used elsewhere in this app.
 */
@Service
public class GmailInboxSyncService {

    private static final Logger log = LoggerFactory.getLogger(GmailInboxSyncService.class);

    /** Mirrors {@code ApplicationEmailMatchService.MAX_MESSAGES} — same runaway-scan guard, same cap. */
    private static final int MAX_MESSAGES = 200;

    private final GmailOAuthService oauthService;
    private final AbstractMailFetcher mailFetcher;
    private final UserManager userManager;
    private final GmailInboxMessageManager gmailInboxMessageManager;
    private final ApplicationEmailMatchService emailMatchService;
    private final JobPostingManager jobPostingManager;

    /** Single daemon worker for the full-mailbox backfill — same idiom as {@link GmailContentFetchQueue}. */
    private final ExecutorService worker;
    /** Start-guard: {@code compareAndSet(false, true)} makes {@link #startFullSync()} idempotent. */
    private final AtomicBoolean running = new AtomicBoolean(false);
    /** Live progress snapshot read by {@link #getSyncStatus()} polls; updated after every page. */
    private final AtomicReference<SyncStatus> status = new AtomicReference<>(SyncStatus.idle());

    public GmailInboxSyncService(GmailOAuthService oauthService,
                                 AbstractMailFetcher mailFetcher,
                                 UserManager userManager,
                                 GmailInboxMessageManager gmailInboxMessageManager,
                                 ApplicationEmailMatchService emailMatchService,
                                 JobPostingManager jobPostingManager) {
        this.oauthService = oauthService;
        this.mailFetcher = mailFetcher;
        this.userManager = userManager;
        this.gmailInboxMessageManager = gmailInboxMessageManager;
        this.emailMatchService = emailMatchService;
        this.jobPostingManager = jobPostingManager;
        this.worker = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "gmail-full-sync");
            t.setDaemon(true);
            return t;
        });
    }

    /** Outcome of one lightweight refresh: how many new stub rows were inserted. */
    public record RefreshResult(int newCount) {}

    /**
     * Live progress of the background full-mailbox backfill, polled by the frontend. {@code running} flips to
     * {@code false} when the run finishes (mailbox fully paged) or aborts on error; the final snapshot stays
     * readable for one last poll. {@code queuedIds} are the {@code EMAIL_CLASSIFY} job ids to poll next.
     */
    public record SyncStatus(boolean running, int pagesProcessed, int messagesSeen, int newInboxRows,
                             int matchedCount, List<String> queuedIds, String lastError) {
        static SyncStatus idle() {
            return new SyncStatus(false, 0, 0, 0, 0, List.of(), null);
        }
    }

    /**
     * Lists inbox message ids (undated — most recent, capped at {@code MAX_MESSAGES}), diffs against the ids
     * already present in {@code gmail_inbox_messages}, and inserts a metadata-only stub row ({@code PENDING})
     * for each new one.
     */
    public RefreshResult refresh() {
        Long userId = userManager.getDefaultUserId();
        String accessToken = oauthService.getAccessToken(userId);
        List<String> messageIds = mailFetcher.listMessageIds(accessToken, MAX_MESSAGES);
        if (messageIds.isEmpty()) {
            return new RefreshResult(0);
        }

        Set<String> existing = gmailInboxMessageManager.existingIds(userId, messageIds);
        int newCount = fetchAndSaveNewMessages(userId, accessToken, messageIds, existing);
        log.info("Inbox sync: {} ids listed ({} already known, {} new stub rows inserted)",
                messageIds.size(), existing.size(), newCount);
        return new RefreshResult(newCount);
    }

    /**
     * For each listed id not already in {@code existing}, fetches its {@code format=metadata} headers+snippet
     * and inserts a metadata-only stub row ({@code bodyText=null}, {@code contentStatus=PENDING}) via
     * {@code saveIfAbsent}. Returns the number of new stub rows inserted. Shared by {@link #refresh()} and the
     * full-mailbox backfill's per-page insert step.
     */
    private int fetchAndSaveNewMessages(Long userId, String accessToken, List<String> messageIds, Set<String> existing) {
        int newCount = 0;
        for (String messageId : messageIds) {
            if (existing.contains(messageId)) continue;
            AbstractMailFetcher.MailMessage msg = mailFetcher.fetchMetadata(accessToken, messageId);
            if (msg == null) continue;
            gmailInboxMessageManager.saveIfAbsent(new GmailInboxMessage(userId, msg.id(), msg.senderEmail(),
                    msg.senderDomain(), msg.subject(), msg.snippet(), null, msg.receivedAt(),
                    GmailInboxMessage.PENDING));
            newCount++;
        }
        return newCount;
    }

    // --- full-mailbox backfill (background worker) ---

    /**
     * Idempotently starts the background full-mailbox backfill. Returns {@code false} (no-op) if a run is
     * already in progress; otherwise flips to running, submits the work to the daemon worker, and returns
     * {@code true}. Fire-and-forget — the caller polls {@link #getSyncStatus()} for progress.
     */
    public boolean startFullSync() {
        if (!running.compareAndSet(false, true)) return false;
        status.set(new SyncStatus(true, 0, 0, 0, 0, List.of(), null));
        worker.submit(this::runFullSync);
        return true;
    }

    /** Snapshot read of the current/last backfill progress, for polling. */
    public SyncStatus getSyncStatus() {
        return status.get();
    }

    /**
     * The backfill body, run on the daemon thread. Resolves user/token once, snapshots {@code findApplied()}
     * once (acceptable even though the run may span minutes), then walks every page via
     * {@link AbstractMailFetcher#listInboxPage} until {@code nextPageToken} is null, running the
     * metadata → conditional-body → match pipeline per page and publishing live progress after each. Any
     * exception aborts the run (recorded into {@code lastError}); {@code running} is always cleared in the
     * {@code finally} so the button/poll never gets stuck.
     */
    private void runFullSync() {
        int pagesProcessed = 0;
        int messagesSeen = 0;
        int newInboxRows = 0;
        int matchedCount = 0;
        List<String> queuedIds = new ArrayList<>();
        String lastError = null;
        try {
            Long userId = userManager.getDefaultUserId();
            String accessToken = oauthService.getAccessToken(userId);
            List<JobPosting> applied = jobPostingManager.findApplied();
            log.info("Full sync: starting full-mailbox backfill ({} applied vacancies)", applied.size());

            String pageToken = null;
            do {
                AbstractMailFetcher.MessagePage page = mailFetcher.listInboxPage(accessToken, pageToken);
                pageToken = page.nextPageToken();
                List<String> ids = page.ids();
                if (!ids.isEmpty()) {
                    // Insert metadata-only stubs for genuinely-new ids (bulk diff, cheap fetch).
                    Set<String> existing = gmailInboxMessageManager.existingIds(userId, ids);
                    newInboxRows += fetchAndSaveNewMessages(userId, accessToken, ids, existing);

                    // Then match EVERY id in the page (new and already-known) against the applied snapshot.
                    for (String id : ids) {
                        messagesSeen++;
                        GmailInboxMessage row = gmailInboxMessageManager.findByGmailMessageId(userId, id).orElse(null);
                        if (row == null) continue; // metadata fetch failed & no stub inserted — nothing to match

                        // Cheap metadata-only company filter FIRST — only pay for a body fetch on a hit.
                        boolean anyCompanyMatch = false;
                        for (JobPosting job : applied) {
                            if (emailMatchService.companyMatchesSender(job.getCompany(), row.getSenderDomain())) {
                                anyCompanyMatch = true;
                                break;
                            }
                        }
                        if (!anyCompanyMatch) continue;

                        String bodyText = row.getBodyText();
                        String stat = row.getContentStatus();
                        boolean needsFetch = GmailInboxMessage.PENDING.equals(stat)
                                || GmailInboxMessage.FAILED.equals(stat) || bodyText == null;
                        if (needsFetch) {
                            AbstractMailFetcher.MailMessage full = mailFetcher.fetch(accessToken, id);
                            if (full == null) {
                                gmailInboxMessageManager.updateBody(userId, id, null, GmailInboxMessage.FAILED);
                                bodyText = null;
                            } else {
                                gmailInboxMessageManager.updateBody(userId, id, full.bodyText(), GmailInboxMessage.FETCHED);
                                bodyText = full.bodyText();
                            }
                        }

                        AbstractMailFetcher.MailMessage msg = new AbstractMailFetcher.MailMessage(
                                row.getGmailMessageId(), row.getSenderEmail(), row.getSenderDomain(),
                                row.getSubject(), row.getSnippet(), bodyText, row.getReceivedAt());
                        ApplicationEmailMatchService.MatchOutcome outcome =
                                emailMatchService.matchAgainstApplied(applied, msg);
                        matchedCount += outcome.matchedCount();
                        queuedIds.addAll(outcome.queuedIds());
                    }
                }
                pagesProcessed++;
                // Publish live progress after each page so polls see it mid-run.
                status.set(new SyncStatus(true, pagesProcessed, messagesSeen, newInboxRows,
                        matchedCount, List.copyOf(queuedIds), null));
            } while (pageToken != null);

            log.info("Full sync: done — {} pages, {} messages seen, {} new stub rows, {} matches queued",
                    pagesProcessed, messagesSeen, newInboxRows, matchedCount);
        } catch (Exception e) {
            lastError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            log.warn("Full sync: aborted after {} pages: {}", pagesProcessed, lastError, e);
        } finally {
            status.set(new SyncStatus(false, pagesProcessed, messagesSeen, newInboxRows,
                    matchedCount, List.copyOf(queuedIds), lastError));
            running.set(false);
        }
    }

    @PreDestroy
    public void shutdown() {
        worker.shutdownNow();
    }
}

package com.jobsearcher.web;

import com.jobsearcher.manager.UserGmailCredentialsManager;
import com.jobsearcher.manager.GmailInboxMessageManager;
import com.jobsearcher.manager.JobApplicationEmailMatchManager;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.manager.UserManager;
import com.jobsearcher.model.GmailInboxMessage;
import com.jobsearcher.model.JobApplicationEmailMatch;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.service.GmailContentFetchQueue;
import com.jobsearcher.service.GmailInboxSyncService;
import com.jobsearcher.service.LinkedInJobAlertParser;
import com.jobsearcher.service.RateLimiterService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The "Applications" page — every vacancy the user has applied to, each with the latest Gmail-reply
 * classification badge, plus the manually-triggered "Check email" scan.
 *
 * <p>Follows the enqueue → poll pattern used by {@code CvGenerateController}: {@link #checkEmail()} now
 * starts (or continues) {@link GmailInboxSyncService}'s background full-mailbox backfill and returns
 * immediately; the frontend polls {@link #checkEmailStatus()} until the run finishes, then polls the
 * per-email LLM classifications it spawned by id via {@link #pollEmailClassify}. Gmail's current user is
 * resolved at runtime via {@link UserManager#getDefaultUserId()} — the same single-tenant seam
 * {@code GmailSyncController} uses.
 */
@Controller
public class ApplicationsController {

    private static final Logger log = LoggerFactory.getLogger(ApplicationsController.class);

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");

    private final JobPostingManager jobPostingManager;
    private final JobApplicationEmailMatchManager matchManager;
    private final UserGmailCredentialsManager gmailCredentials;
    private final RateLimiterService rateLimiterService;
    private final UserManager userManager;
    private final GmailInboxMessageManager gmailInboxMessageManager;
    private final GmailInboxSyncService gmailInboxSyncService;
    private final GmailContentFetchQueue gmailContentFetchQueue;
    private final LinkedInJobAlertParser jobAlertParser;
    private final JsPropertyManager jsPropertyManager;

    public ApplicationsController(JobPostingManager jobPostingManager,
                                  JobApplicationEmailMatchManager matchManager,
                                  UserGmailCredentialsManager gmailCredentials,
                                  RateLimiterService rateLimiterService,
                                  UserManager userManager,
                                  GmailInboxMessageManager gmailInboxMessageManager,
                                  GmailInboxSyncService gmailInboxSyncService,
                                  GmailContentFetchQueue gmailContentFetchQueue,
                                  LinkedInJobAlertParser jobAlertParser,
                                  JsPropertyManager jsPropertyManager) {
        this.jobPostingManager = jobPostingManager;
        this.matchManager = matchManager;
        this.gmailCredentials = gmailCredentials;
        this.rateLimiterService = rateLimiterService;
        this.userManager = userManager;
        this.gmailInboxMessageManager = gmailInboxMessageManager;
        this.gmailInboxSyncService = gmailInboxSyncService;
        this.gmailContentFetchQueue = gmailContentFetchQueue;
        this.jobAlertParser = jobAlertParser;
        this.jsPropertyManager = jsPropertyManager;
    }

    /** Applications page: every applied vacancy + its latest email-classification badge. */
    @GetMapping("/applications")
    public String applicationsPage(Model model) {
        List<JobPosting> applied = jobPostingManager.findApplied();
        List<String> jobIds = applied.stream().map(JobPosting::getJobId).toList();
        Map<String, JobApplicationEmailMatch> latest = matchManager.latestByJobId(jobIds);

        List<Map<String, Object>> rows = new ArrayList<>();
        for (JobPosting job : applied) {
            Map<String, Object> row = new HashMap<>();
            row.put("jobId", job.getJobId());
            row.put("title", job.getTitle());
            row.put("company", job.getCompany());
            row.put("url", job.getUrl());
            row.put("appliedAt", job.getAppliedAt() == null ? "" : job.getAppliedAt().format(DATE_FMT));
            JobApplicationEmailMatch match = latest.get(job.getJobId());
            row.put("classification", match == null ? null : match.getClassification());
            row.put("classificationReason", match == null ? null : match.getClassificationReason());
            row.put("hasMatch", match != null);
            rows.add(row);
        }
        model.addAttribute("applications", rows);
        model.addAttribute("gmailConnected", gmailCredentials.isConnected(userManager.getDefaultUserId()));
        return "applications";
    }

    /**
     * Starts (or continues) the background full-mailbox backfill + "Отклики" matching
     * ({@link GmailInboxSyncService#startFullSync()}) and returns immediately — fire-and-forget. The
     * frontend polls {@link #checkEmailStatus()} for progress and the queued classification job ids.
     * {@code 409 {error}} (not a stack trace) when Gmail isn't connected yet, else {@code 200 {started}}
     * ({@code false} means a run was already in progress — the poll loop picks it up either way).
     */
    @PostMapping("/api/applications/check-email")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> checkEmail() {
        if (!gmailCredentials.isConnected(userManager.getDefaultUserId())) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                    "error", "Gmail не подключён — подключите его на странице /llm-config."));
        }
        boolean started = gmailInboxSyncService.startFullSync();
        return ResponseEntity.ok(Map.of("started", started));
    }

    /** Polls the background full-mailbox backfill's live progress — see {@link GmailInboxSyncService.SyncStatus}. */
    @GetMapping("/api/applications/check-email/status")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> checkEmailStatus() {
        GmailInboxSyncService.SyncStatus s = gmailInboxSyncService.getSyncStatus();
        Map<String, Object> body = new HashMap<>();
        body.put("running", s.running());
        body.put("pagesProcessed", s.pagesProcessed());
        body.put("messagesSeen", s.messagesSeen());
        body.put("newInboxRows", s.newInboxRows());
        body.put("matchedCount", s.matchedCount());
        body.put("queuedIds", s.queuedIds());
        body.put("lastError", s.lastError());
        return ResponseEntity.ok(body);
    }

    /** Polls a queued email-classification job — mirrors {@code GET /api/cv-generate/poll/{id}}. */
    @GetMapping("/api/applications/email-classify/poll/{id}")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> pollEmailClassify(@PathVariable String id) {
        return rateLimiterService.pollResult(id)
                .map(r -> {
                    Map<String, Object> body = new HashMap<>();
                    body.put("status", r.status());
                    if ("DONE".equals(r.status())) {
                        body.putAll(r.result());
                    } else {
                        body.put("error", r.error());
                    }
                    return ResponseEntity.ok(body);
                })
                .orElse(ResponseEntity.ok(Map.of("status", "PENDING")));
    }

    /**
     * All matched emails for one vacancy, newest first — backs the per-vacancy "history" modal. Filters
     * out any match received at or before {@code appliedAt}, mirroring the date gate
     * {@link com.jobsearcher.service.ApplicationEmailMatchService#matchAgainstApplied} applies when
     * creating matches — a safety net for rows that predate that gate (either timestamp missing skips
     * the filter, same as the write-time check).
     */
    @GetMapping("/api/applications/{jobId}/email-matches")
    @ResponseBody
    public ResponseEntity<List<Map<String, Object>>> emailMatches(@PathVariable String jobId) {
        var appliedAt = jobPostingManager.findByJobId(jobId).map(JobPosting::getAppliedAt).orElse(null);
        List<Map<String, Object>> matches = matchManager.findByJobId(jobId).stream()
                .filter(m -> appliedAt == null || m.getReceivedAt() == null || m.getReceivedAt().isAfter(appliedAt))
                .map(this::toDto)
                .toList();
        return ResponseEntity.ok(matches);
    }

    /** Paginated "all inbox mail" list backing the "Вся почта" tab — every message the check-email scan has examined (matched or not). */
    @GetMapping("/api/applications/inbox")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> inboxPage(@RequestParam(defaultValue = "0") int page) {
        Long userId = userManager.getDefaultUserId();
        Page<GmailInboxMessage> inboxPage = gmailInboxMessageManager.findPage(userId, PageRequest.of(page, 20));
        List<Map<String, Object>> content = inboxPage.getContent().stream().map(this::toInboxDto).toList();
        Map<String, Object> body = new HashMap<>();
        body.put("content", content);
        body.put("page", inboxPage.getNumber());
        body.put("totalPages", inboxPage.getTotalPages());
        body.put("totalElements", inboxPage.getTotalElements());
        return ResponseEntity.ok(body);
    }

    /**
     * Triggers the lightweight "Вся почта" refresh ({@link GmailInboxSyncService#refresh()}) — list ids,
     * diff against the DB, cheap metadata fetch for genuinely new ones. Independent of {@link #checkEmail()}
     * — never does a {@code format=full} fetch, so it stays fast even the first time it runs.
     */
    @PostMapping("/api/applications/inbox/refresh")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> refreshInbox() {
        if (!gmailCredentials.isConnected(userManager.getDefaultUserId())) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                    "error", "Gmail не подключён — подключите его на странице /llm-config."));
        }
        try {
            GmailInboxSyncService.RefreshResult result = gmailInboxSyncService.refresh();
            return ResponseEntity.ok(Map.of("newCount", result.newCount()));
        } catch (Exception e) {
            log.warn("Applications: inbox refresh failed", e);
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of(
                    "error", "Не удалось обновить список писем: " + e.getMessage()));
        }
    }

    /**
     * Queues the body fetch for one "Вся почта" row (see {@link GmailContentFetchQueue}) — a 404 if the
     * row doesn't exist, else 202 (idempotent: calling this again while already queued/fetched is harmless).
     * Also re-queues a row stuck {@code FAILED} (e.g. a transient Gmail API timeout) so re-opening it retries
     * the fetch instead of permanently showing the snippet fallback. The frontend polls {@link #inboxRow}
     * until {@code contentStatus} settles.
     */
    @PostMapping("/api/applications/inbox/{id}/fetch-content")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> fetchInboxContent(@PathVariable Long id) {
        Long userId = userManager.getDefaultUserId();
        GmailInboxMessage row = gmailInboxMessageManager.findById(id).orElse(null);
        if (row == null || !row.getUserId().equals(userId)) {
            return ResponseEntity.notFound().build();
        }
        if (GmailInboxMessage.PENDING.equals(row.getContentStatus()) || GmailInboxMessage.FAILED.equals(row.getContentStatus())) {
            gmailContentFetchQueue.enqueue(userId, row.getGmailMessageId());
        }
        return ResponseEntity.accepted().body(Map.of("status", "queued"));
    }

    /** Current live "Вся почта" body-fetch worker-pool size — {@code {"threads": <int>}}. */
    @GetMapping("/api/applications/mail-fetch-config")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> getMailFetchConfig() {
        return ResponseEntity.ok(Map.of("threads", gmailContentFetchQueue.getPoolSize()));
    }

    /**
     * Sets the "Вся почта" body-fetch worker-pool size. Body {@code {"threads": <positive int>}} — a 400 when
     * it's missing/non-numeric or {@code <= 0}. Persists it under {@link GmailContentFetchQueue#THREAD_COUNT_KEY}
     * (so it survives a restart) and applies it live via {@link GmailContentFetchQueue#setPoolSize}; returns 204.
     */
    @PutMapping("/api/applications/mail-fetch-config")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> saveMailFetchConfig(@RequestBody Map<String, Object> body) {
        int threads;
        try {
            threads = Integer.parseInt(String.valueOf(body.get("threads")).trim());
        } catch (NumberFormatException e) {
            return ResponseEntity.badRequest().body(Map.of("error", "threads должно быть целым числом"));
        }
        if (threads <= 0) {
            return ResponseEntity.badRequest().body(Map.of("error", "threads должно быть положительным числом"));
        }
        jsPropertyManager.save(new JsProperty(GmailContentFetchQueue.THREAD_COUNT_KEY, String.valueOf(threads)));
        gmailContentFetchQueue.setPoolSize(threads);
        return ResponseEntity.noContent().build();
    }

    /** Single-row read, for the frontend to poll after {@link #fetchInboxContent} until content settles. */
    @GetMapping("/api/applications/inbox/{id}")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> inboxRow(@PathVariable Long id) {
        Long userId = userManager.getDefaultUserId();
        GmailInboxMessage row = gmailInboxMessageManager.findById(id).orElse(null);
        if (row == null || !row.getUserId().equals(userId)) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(toInboxDto(row));
    }

    /**
     * If this "Вся почта" row is a LinkedIn job-alert digest (sender {@code jobalerts-noreply@linkedin.com}
     * with "View job:" lines — see {@link LinkedInJobAlertParser#isJobAlert}), parses it into structured
     * job cards, cross-checks each against {@code job_postings} ({@code "linkedin-" + id}) and resolves the
     * link server-side: an in-app {@code /vacancy?id=linkedin-<id>} when the job is already scraped, else the
     * cleaned external {@code https://www.linkedin.com/jobs/view/<id>/}. Returns {@code {isDigest:false}} for
     * anything else, so the frontend falls back to its plain pre-wrap rendering. 404 if the row isn't owned
     * by the current user.
     */
    @GetMapping("/api/applications/inbox/{id}/job-alert")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> inboxJobAlert(@PathVariable Long id) {
        Long userId = userManager.getDefaultUserId();
        GmailInboxMessage row = gmailInboxMessageManager.findById(id).orElse(null);
        if (row == null || !row.getUserId().equals(userId)) {
            return ResponseEntity.notFound().build();
        }
        if (!jobAlertParser.isJobAlert(row.getSenderEmail(), row.getBodyText())) {
            return ResponseEntity.ok(Map.of("isDigest", false));
        }
        List<Map<String, Object>> jobs = new ArrayList<>();
        for (LinkedInJobAlertParser.ParsedJob p : jobAlertParser.parse(row.getBodyText())) {
            boolean matched = jobPostingManager.findByJobId("linkedin-" + p.linkedinJobId()).isPresent();
            Map<String, Object> job = new HashMap<>();
            job.put("title", p.title());
            job.put("company", p.company());
            job.put("location", p.location());
            job.put("badge", p.badge());
            job.put("linkedinJobId", p.linkedinJobId());
            job.put("matched", matched);
            job.put("url", matched
                    ? "/vacancy?id=linkedin-" + p.linkedinJobId()
                    : "https://www.linkedin.com/jobs/view/" + p.linkedinJobId() + "/");
            jobs.add(job);
        }
        Map<String, Object> body = new HashMap<>();
        body.put("isDigest", true);
        body.put("jobs", jobs);
        return ResponseEntity.ok(body);
    }

    private Map<String, Object> toInboxDto(GmailInboxMessage m) {
        Map<String, Object> dto = new HashMap<>();
        dto.put("id", m.getId());
        dto.put("messageId", m.getGmailMessageId());
        dto.put("senderEmail", m.getSenderEmail());
        dto.put("subject", m.getSubject());
        dto.put("snippet", m.getSnippet());
        dto.put("bodyText", m.getBodyText());
        dto.put("receivedAt", m.getReceivedAt() == null ? null : m.getReceivedAt().format(DATE_FMT));
        // Null (legacy rows predating this column) is treated as already-fetched — they'll never have a
        // fuller body than whatever they were inserted with.
        dto.put("contentStatus", m.getContentStatus() == null ? GmailInboxMessage.FETCHED : m.getContentStatus());
        return dto;
    }

    private Map<String, Object> toDto(JobApplicationEmailMatch m) {
        Map<String, Object> dto = new HashMap<>();
        dto.put("id", m.getId());
        dto.put("subject", m.getSubject());
        dto.put("senderEmail", m.getSenderEmail());
        dto.put("senderDomain", m.getSenderDomain());
        dto.put("snippet", m.getSnippet());
        dto.put("classification", m.getClassification());
        dto.put("classificationReason", m.getClassificationReason());
        dto.put("receivedAt", m.getReceivedAt() == null ? null : m.getReceivedAt().format(DATE_FMT));
        return dto;
    }
}

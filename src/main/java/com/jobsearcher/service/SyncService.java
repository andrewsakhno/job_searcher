package com.jobsearcher.service;

import com.jobsearcher.config.DefaultValuesConfig;
import com.jobsearcher.manager.AppliedVacancyManager;
import com.jobsearcher.manager.FacebookPostManager;
import com.jobsearcher.manager.FilterStateManager;
import com.jobsearcher.manager.GeneratedCvManager;
import com.jobsearcher.manager.JobApplicationEmailMatchManager;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.manager.KnowledgeBankManager;
import com.jobsearcher.manager.LinkedinReadyDraftManager;
import com.jobsearcher.manager.NoteManager;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.model.KnowledgeBankEntry;
import com.jobsearcher.model.KnowledgeBankSource;
import com.jobsearcher.model.LinkedinReadyDraft;
import com.jobsearcher.model.Note;
import com.jobsearcher.service.llm.LLMGeminiEngine;
import com.jobsearcher.web.sync.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.stream.Collectors;

@Service
@Transactional
public class SyncService {

    private static final DateTimeFormatter DT_FMT = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    /**
     * Safety margin subtracted from {@code syncedAt} before it's returned as the client's new
     * cursor for {@link #buildRemovedJobIds}. Vacancy delivery itself no longer uses a timestamp
     * cursor (see {@link #buildVacancyDelta}), but archived-vacancy pruning still does — "Compact
     * Vacancies" archives a batch inside one transaction, and a row isn't visible to other
     * connections until that transaction commits. Without this buffer, a sync landing mid-compact
     * could advance the cursor past an {@code archivedAt} that was about to commit but wasn't
     * visible yet, permanently skipping it (the next removedJobIds query only looks for rows newer
     * than the cursor). The buffer must exceed the longest expected compact-batch transaction
     * duration.
     */
    private static final long SYNC_CURSOR_SAFETY_BUFFER_SECONDS = 60;

    /**
     * Default "days back" window for {@link #buildFacebookPosts} when the Android client doesn't send
     * its own (e.g. an old app build) — wider than the webapp's own {@code /fbgroups} default (24h) so
     * a phone that skips a day of background syncs doesn't miss a post entirely. Overridable per-request
     * via {@code SyncRequest#getFacebookPostsDays()}/{@code FacebookPostsSyncRequest#getDays()}, the FB
     * Groups tab's local "days" filter (see {@code FacebookPostsFragment}), since the fixed 3-day window
     * otherwise hides everything scraped earlier even when the webapp's own history goes back further.
     */
    public static final int DEFAULT_FACEBOOK_POSTS_SYNC_DAYS = 3;

    private final JobPostingManager jobPostingManager;
    private final AppliedVacancyManager appliedVacancyManager;
    private final NoteManager noteManager;
    private final FilterStateManager filterStateManager;
    private final CvMatchService cvMatchService;
    private final GeneratedCvManager generatedCvManager;
    private final JobApplicationEmailMatchManager matchManager;
    private final KnowledgeBankManager knowledgeBankManager;
    private final LinkedinReadyDraftManager linkedinReadyDraftManager;
    private final LLMGeminiEngine geminiEngine;
    private final JsPropertyManager jsPropertyManager;
    private final DefaultValuesConfig defaultValuesConfig;
    private final FacebookPostManager facebookPostManager;
    private final GeneratedCvSyncBuilder generatedCvSyncBuilder;
    private final RecommendedExpiryService recommendedExpiryService;

    public SyncService(JobPostingManager jobPostingManager,
                       AppliedVacancyManager appliedVacancyManager,
                       NoteManager noteManager,
                       FilterStateManager filterStateManager,
                       CvMatchService cvMatchService,
                       GeneratedCvManager generatedCvManager,
                       JobApplicationEmailMatchManager matchManager,
                       KnowledgeBankManager knowledgeBankManager,
                       LinkedinReadyDraftManager linkedinReadyDraftManager,
                       LLMGeminiEngine geminiEngine,
                       JsPropertyManager jsPropertyManager,
                       DefaultValuesConfig defaultValuesConfig,
                       FacebookPostManager facebookPostManager,
                       GeneratedCvSyncBuilder generatedCvSyncBuilder,
                       RecommendedExpiryService recommendedExpiryService) {
        this.jobPostingManager = jobPostingManager;
        this.appliedVacancyManager = appliedVacancyManager;
        this.noteManager = noteManager;
        this.filterStateManager = filterStateManager;
        this.cvMatchService = cvMatchService;
        this.generatedCvManager = generatedCvManager;
        this.matchManager = matchManager;
        this.knowledgeBankManager = knowledgeBankManager;
        this.linkedinReadyDraftManager = linkedinReadyDraftManager;
        this.geminiEngine = geminiEngine;
        this.jsPropertyManager = jsPropertyManager;
        this.defaultValuesConfig = defaultValuesConfig;
        this.facebookPostManager = facebookPostManager;
        this.generatedCvSyncBuilder = generatedCvSyncBuilder;
        this.recommendedExpiryService = recommendedExpiryService;
    }

    public SyncResponse sync(SyncRequest request) {
        LocalDateTime lastSyncAt = parseDateTime(request.getLastSyncAt());
        // Outbox clients get vacancies and Facebook posts through /api/sync/exchange instead.
        boolean outbox = request.isOutboxMode();

        if (!outbox) {
            applyVacancyDeliveryAcks(request.getAcknowledgedVacancyJobIds());
            applyVacancyStatusUpdates(request.getVacancyStatusUpdates());
        }
        applyFilterChanges(request.getFilterAdds(), request.getFilterRemoves());
        applyNoteChanges(request.getNoteUpserts(), request.getNoteDeletes());
        if (!outbox) {
            applyMarkedChanges(request.getMarkedUpdates());
            applyRecommendedClears(request.getRecommendedClears());
        }
        recommendedExpiryService.applyConfiguredDays(request.getRecommendedExpiryDays());
        applyKnowledgeBankResolutions(request.getKnowledgeBankResolutions());
        applyKnowledgeBankInterviews(request.getKnowledgeBankInterviews());
        applyLinkedinNotificationDismissals(request.getLinkedinNotificationDismissals());
        if (!outbox) {
            applyFacebookPostDeletions(request.getFacebookPostDeletions());
            applyFacebookPostHidden(request.getFacebookPostHidden());
            applyFacebookPostUseful(request.getFacebookPostUseful());
        }

        LocalDateTime syncedAt = LocalDateTime.now().minusSeconds(SYNC_CURSOR_SAFETY_BUFFER_SECONDS);
        CvMatchService.Thresholds thresholds = cvMatchService.getThresholds();
        SyncResponse response = new SyncResponse(
            formatDateTime(syncedAt),
            outbox ? List.of() : buildVacancyDelta(lastSyncAt),
            outbox ? List.of() : buildRemovedJobIds(lastSyncAt),
            buildFilterEntries(),
            buildNotes(),
            thresholds.green(),
            thresholds.yellowLow(),
            thresholds.yellowHigh(),
            generatedCvManager.findAllJobIds(),
            // null = "no reconcile this time": the device keeps whatever vacancies it has.
            outbox ? null : jobPostingManager.findAllJobIds(),
            buildEmailMatches(),
            geminiEngine.currentApiKey(),
            geminiEngine.configuredPaidModels(),
            geminiEngine.currentFreeApiKey(),
            geminiEngine.configuredFreeModels(),
            currentKbDialoguePrompt(),
            currentKbQuizPrompt(),
            buildKnowledgeBankDrafts(),
            buildLinkedinNotifications(),
            outbox ? null : buildFacebookPosts(request.getFacebookPostsDays())
        );
        response.setGeneratedCvs(generatedCvSyncBuilder.build(request.getCachedCvStamps()));
        return response;
    }

    /** Applies Android-run AI Assistant dialogue outcomes — see {@link KnowledgeBankManager#applyAndroidResolution}. */
    private void applyKnowledgeBankResolutions(List<KnowledgeBankResolutionDto> resolutions) {
        if (resolutions == null || resolutions.isEmpty()) return;
        for (KnowledgeBankResolutionDto r : resolutions) {
            knowledgeBankManager.applyAndroidResolution(r.getEntryId(), r.getStatus(), r.getAiAssistantResult(), r.getDialogueTranscript());
        }
    }

    /**
     * Applies "skill gap" captures queued offline from the Android CV-match Differences pills —
     * same {@code createDraft} write as the webapp's {@code KnowledgeBankController#interview}, just
     * batched. An incomplete entry (missing field) is silently dropped rather than failing the whole
     * sync, since the webapp-side validation that would normally reject it already happened once on
     * the phone when the candidate saved the form.
     */
    private void applyKnowledgeBankInterviews(List<KnowledgeBankInterviewDto> interviews) {
        if (interviews == null || interviews.isEmpty()) return;
        for (KnowledgeBankInterviewDto dto : interviews) {
            if (isBlank(dto.getJobId()) || isBlank(dto.getSkill()) || isBlank(dto.getProject()) || isBlank(dto.getDescription())) {
                continue;
            }
            String question = String.format(KnowledgeBankManager.INTERVIEW_QUESTION_TEMPLATE, dto.getSkill());
            String vacancyText = jobPostingManager.findByJobId(dto.getJobId()).map(JobPosting::getDescription).orElse(null);
            knowledgeBankManager.createDraft(dto.getProject(), dto.getProjectId(), dto.getSkill(), dto.getDescription(),
                    question, KnowledgeBankSource.DIALOGUE, dto.getJobId(), vacancyText);
        }
    }

    private boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    /** Same fallback {@code KnowledgeBankDialogueController#getDialogueSettings} uses — the saved override or {@code default-values.yml}'s text. */
    private String currentKbDialoguePrompt() {
        String defaultPrompt = defaultValuesConfig.getKbDialoguePrompt();
        return jsPropertyManager.findById(KnowledgeBankDialogueService.PROMPT_KEY)
                .map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(defaultPrompt);
    }

    /** Same fallback {@code KnowledgeBankDialogueController#getQuizSettings} uses — the saved override or {@code default-values.yml}'s text. */
    private String currentKbQuizPrompt() {
        String defaultPrompt = defaultValuesConfig.getKbQuizPrompt();
        return jsPropertyManager.findById(KnowledgeBankDialogueService.QUIZ_PROMPT_KEY)
                .map(JsProperty::getValue)
                .filter(v -> !v.isBlank())
                .orElse(defaultPrompt);
    }

    /**
     * Full current DRAFT/IN_PROGRESS/GAP queue plus the LEARNT quiz queue — mirrors
     * {@link KnowledgeBankManager#findDraftQueue()} + {@link KnowledgeBankManager#findLearntQueue()},
     * wire-shaped for Android. Kept as one combined list (Android tells them apart via
     * {@link KnowledgeBankEntryDto#getStatus()}) since both feed the same local mirror/queue widget.
     */
    private List<KnowledgeBankEntryDto> buildKnowledgeBankDrafts() {
        return java.util.stream.Stream.concat(
                        knowledgeBankManager.findDraftQueue().stream(),
                        knowledgeBankManager.findLearntQueue().stream())
                .map(this::toKnowledgeBankEntryDto)
                .collect(Collectors.toList());
    }

    private KnowledgeBankEntryDto toKnowledgeBankEntryDto(KnowledgeBankEntry e) {
        KnowledgeBankEntryDto dto = new KnowledgeBankEntryDto();
        dto.setId(e.getId());
        dto.setProject(e.getProject());
        dto.setSkill(e.getSkill());
        dto.setDescription(e.getDescription());
        dto.setJobId(e.getJobId());
        dto.setVacancyText(e.getVacancyText());
        dto.setDialogueTranscript(e.getDialogueTranscript());
        dto.setStatus(e.getStatus());
        return dto;
    }

    /**
     * Confirms sync for jobIds Android reports as durably applied from a previous response's
     * {@code vacancies} delta. Must run before {@link #buildVacancyDelta} so newly-confirmed rows
     * are correctly excluded from this response. See {@code JobPostingRepository.confirmAndroidSynced}
     * for why a stale ack (row changed again since delivery) is safely ignored rather than applied.
     */
    private void applyVacancyDeliveryAcks(List<String> acknowledgedJobIds) {
        jobPostingManager.confirmAndroidSynced(acknowledgedJobIds);
    }

    public void applyVacancyStatusUpdates(List<VacancyStatusUpdateDto> updates) {
        if (updates == null || updates.isEmpty()) return;
        for (VacancyStatusUpdateDto u : updates) {
            jobPostingManager.findByJobId(u.getJobId()).ifPresent(job -> {
                boolean changed = false;

                boolean justApplied = false;
                if (u.getAppliedAt() != null && job.getAppliedAt() == null) {
                    job.setAppliedAt(parseDateTime(u.getAppliedAt()));
                    changed = true;
                    justApplied = true;
                }
                if (Boolean.TRUE.equals(u.getDismissed()) && !job.isDismissed()) {
                    job.setDismissed(true);
                    if (job.isMarked()) {
                        job.setMarked(false);
                        job.setMarkedAt(LocalDateTime.now());
                    }
                    changed = true;
                }
                if (u.getRecruiter() != null && !u.getRecruiter().isBlank()
                        && (job.getRecruiter() == null || job.getRecruiter().isBlank())) {
                    job.setRecruiter(u.getRecruiter());
                    changed = true;
                }
                if (changed) {
                    job.setLastModifiedAt(LocalDateTime.now());
                    jobPostingManager.save(job);
                    if (justApplied) appliedVacancyManager.recordApplication(job);
                }
            });
        }
    }

    private void applyFilterChanges(List<FilterEntryDto> adds, List<FilterEntryDto> removes) {
        boolean changed = false;
        if (removes != null) {
            for (FilterEntryDto r : removes) {
                filterStateManager.deleteByNameAndValue(r.getFilterType(), r.getValue());
                changed = true;
            }
        }
        if (adds != null) {
            for (FilterEntryDto a : adds) {
                filterStateManager.addOrUpdateEntry(
                    a.getFilterType(), a.getValue(), a.isPreferred(), parseDateTime(a.getAddedAt()));
                changed = true;
            }
        }
        // buildFilterEntries() below reads back via a raw JdbcTemplate query, which won't see these
        // writes until flushed — without this, a filter Android just asked to delete gets echoed
        // straight back in this same response and silently revived on the device.
        if (changed) filterStateManager.flush();
    }

    private void applyNoteChanges(List<NoteDto> upserts, List<Long> deletes) {
        if (deletes != null) {
            for (Long webappId : deletes) {
                if (noteManager.existsById(webappId)) {
                    noteManager.deleteById(webappId);
                }
            }
        }
        if (upserts != null) {
            for (NoteDto dto : upserts) {
                if (dto.getWebappId() == null) {
                    // New note from Android — check by androidId first to avoid duplicates
                    if (dto.getAndroidId() != null) {
                        boolean exists = noteManager.findByAndroidId(dto.getAndroidId()).isPresent();
                        if (exists) continue;
                    }
                    Note note = new Note();
                    note.setText(dto.getText());
                    note.setWidth(dto.getWidth());
                    note.setHeight(dto.getHeight());
                    note.setAndroidId(dto.getAndroidId());
                    LocalDateTime created = dto.getCreatedAt() != null ? parseDateTime(dto.getCreatedAt()) : LocalDateTime.now();
                    note.setCreatedAt(created);
                    note.setUpdatedAt(created);
                    noteManager.save(note);
                } else {
                    noteManager.findById(dto.getWebappId()).ifPresent(existing -> {
                        LocalDateTime androidUpdatedAt = parseDateTime(dto.getUpdatedAt());
                        if (androidUpdatedAt != null
                                && (existing.getUpdatedAt() == null || androidUpdatedAt.isAfter(existing.getUpdatedAt()))) {
                            existing.setText(dto.getText());
                            existing.setWidth(dto.getWidth());
                            existing.setHeight(dto.getHeight());
                            existing.setUpdatedAt(androidUpdatedAt);
                            noteManager.save(existing);
                        }
                    });
                }
            }
        }
    }

    /**
     * Unlike {@code applyVacancyStatusUpdates} (monotonic, first-write-wins — appliedAt/dismissed
     * only ever flip unset→set), {@code marked} must be freely toggleable both ways from either
     * side, so it needs real timestamp-based conflict resolution — mirrors {@code applyNoteChanges}'s
     * "newer wins" compare against the incoming {@code markedAt}.
     */
    public void applyMarkedChanges(List<MarkedUpdateDto> updates) {
        if (updates == null || updates.isEmpty()) return;
        for (MarkedUpdateDto u : updates) {
            jobPostingManager.findByJobId(u.getJobId()).ifPresent(job -> {
                LocalDateTime incoming = parseDateTime(u.getMarkedAt());
                if (incoming != null && (job.getMarkedAt() == null || incoming.isAfter(job.getMarkedAt()))) {
                    job.setMarked(u.getMarked());
                    job.setMarkedAt(incoming);
                    job.setLastModifiedAt(LocalDateTime.now());
                    jobPostingManager.save(job);
                }
            });
        }
    }

    /**
     * Clear-only: Android can only ever un-recommend a vacancy (the flag is set exclusively by the
     * MCP {@code vacancy_set_recommended} tool), so no timestamp compare is needed — same monotonic
     * "flag pushed up, never reset" idiom as dismissed in {@link #applyVacancyStatusUpdates}.
     */
    public void applyRecommendedClears(List<String> jobIds) {
        if (jobIds == null || jobIds.isEmpty()) return;
        for (String jobId : jobIds) {
            jobPostingManager.findByJobId(jobId).ifPresent(job -> {
                if (job.isRecommended()) {
                    job.setRecommended(false);
                    job.setLastModifiedAt(LocalDateTime.now());
                    jobPostingManager.save(job);
                }
            });
        }
    }

    /**
     * Delivers every row not yet confirmed synced to Android (flag-based, not a timestamp cursor
     * — see {@code JobPostingRepository.findPendingAndroidSync}), then marks exactly those rows as
     * delivered (not synced — see {@code JobPosting.androidDeliveredAt}). They're only confirmed
     * synced once Android acks the jobId in a later request (see {@link #applyVacancyDeliveryAcks}),
     * so a response lost in transit (dropped connection, app crash) doesn't permanently mark rows
     * delivered without Android ever having durably applied them — they simply get resent.
     * {@code since == null} (first sync / reinstall) still does a full dump, marked delivered the
     * same way.
     */
    private List<VacancyDto> buildVacancyDelta(LocalDateTime since) {
        List<JobPosting> jobs = since == null
            ? jobPostingManager.findAll()
            : jobPostingManager.findPendingAndroidSync();
        if (!jobs.isEmpty()) {
            jobPostingManager.markAndroidDelivered(jobs.stream().map(JobPosting::getJobId).collect(Collectors.toList()));
        }
        return jobs.stream().map(this::toVacancyDto).collect(Collectors.toList());
    }

    /**
     * Current webapp-authoritative state of a single vacancy, for Android's long-press "Reload"
     * action — a plain read, unlike {@link #buildVacancyDelta} it does not touch the
     * android_delivered_at/android_synced_at bookkeeping. Null if the jobId doesn't exist.
     */
    public VacancyDto getVacancy(String jobId) {
        return jobPostingManager.findByJobId(jobId).map(this::toVacancyDto).orElse(null);
    }

    /**
     * jobIds compacted into {@code archived_vacancies} (via "Compact Vacancies") since the
     * device's last sync — Android deletes these from its local mirror. Null on first sync
     * (nothing local yet to prune).
     */
    private List<String> buildRemovedJobIds(LocalDateTime since) {
        return since == null ? List.of() : jobPostingManager.findArchivedJobIdsSince(since);
    }

    private List<FilterEntryDto> buildFilterEntries() {
        return filterStateManager.loadAllForSync().stream()
            .map(e -> new FilterEntryDto(
                e.filterType(), e.value(), e.preferred(),
                e.updatedAt() != null ? formatDateTime(e.updatedAt()) : null))
            .collect(Collectors.toList());
    }

    private List<NoteDto> buildNotes() {
        return noteManager.findAllByOrderByCreatedAtDesc().stream()
            .map(n -> new NoteDto(
                n.getId(), n.getAndroidId(), n.getText(), n.getWidth(), n.getHeight(),
                formatDateTime(n.getCreatedAt()), formatDateTime(n.getUpdatedAt())))
            .collect(Collectors.toList());
    }

    /**
     * Applies a swipe-to-dismiss from Android's merged LinkedIn Notifications tab — monotonic, same
     * "flag pushed up, never reset" idiom as {@link #applyVacancyStatusUpdates}'s dismissed handling.
     */
    private void applyLinkedinNotificationDismissals(List<Long> ids) {
        if (ids == null || ids.isEmpty()) return;
        for (Long id : ids) {
            linkedinReadyDraftManager.dismiss(id);
        }
    }

    /** Applies swipe-to-delete gestures from Android's FB Groups tab — same soft-delete {@link FacebookPostManager#markDeleted} the webapp fbgroups page's own delete icon uses. */
    private void applyFacebookPostDeletions(List<Long> ids) {
        if (ids == null || ids.isEmpty()) return;
        for (Long id : ids) {
            facebookPostManager.markDeleted(id);
        }
    }

    /** Applies "Скрыть" button taps from Android's FB Groups tab — see {@link FacebookPostManager#markHidden}. */
    private void applyFacebookPostHidden(List<Long> ids) {
        if (ids == null || ids.isEmpty()) return;
        for (Long id : ids) {
            facebookPostManager.markHidden(id);
        }
    }

    /** Applies "Полезно" button taps from Android's FB Groups tab — see {@link FacebookPostManager#markUseful}. */
    private void applyFacebookPostUseful(List<Long> ids) {
        if (ids == null || ids.isEmpty()) return;
        for (Long id : ids) {
            facebookPostManager.markUseful(id);
        }
    }

    /**
     * Scoped counterpart to {@link #sync} for the Android FB Groups tab's pull-to-refresh: pushes
     * just the swipe-deletions/hidden/useful status changes and pulls a fresh {@link #buildFacebookPosts}
     * snapshot, without touching every other synced table (vacancies, notes, filters, ...) a full sync
     * round-trip would also push/pull. Applying hidden/useful here is itself the "relevance
     * recalculation mechanism" the pull-to-refresh triggers: {@link FacebookPostManager#markHidden}
     * excludes the post from relevance entirely, {@link FacebookPostManager#markUseful} pins it to 100.
     */
    public List<FacebookPostDto> syncFacebookPosts(FacebookPostsSyncRequest request) {
        applyFacebookPostDeletions(request.getDeletions());
        applyFacebookPostHidden(request.getHidden());
        applyFacebookPostUseful(request.getUseful());
        return buildFacebookPosts(request.getDays());
    }

    /**
     * Full history (not a delta) of every non-dismissed LinkedIn ready draft ever created, newest
     * first — backs the Android app's single merged LinkedIn Notifications tab (still-pending rows
     * get Send/edit controls, actioned/sent rows render read-only).
     */
    private List<LinkedinReadyDraftDto> buildLinkedinNotifications() {
        return linkedinReadyDraftManager.findHistory().stream().map(d -> {
            LinkedinReadyDraftDto dto = new LinkedinReadyDraftDto();
            dto.setId(d.getId());
            dto.setThreadId(d.getThreadId());
            dto.setThreadUrl(d.getThreadUrl());
            dto.setContactName(d.getContactName());
            dto.setFolder(d.getFolder());
            dto.setReplyText(d.textToSend());
            dto.setConfident(d.isConfident());
            dto.setInsertedAt(formatDateTime(d.getInsertedAt()));
            dto.setApprovedForSend(d.isApprovedForSend());
            dto.setSent(d.isSent());
            dto.setSentAt(formatDateTime(d.getSentAt()));
            dto.setNeedsAnswer(d.isNeedsAnswer());
            dto.setInterpretation(d.getInterpretation());
            dto.setCancelled(d.isCancelled());
            return dto;
        }).collect(Collectors.toList());
    }

    /**
     * Recent Facebook group posts for the Android "FB Groups" tab — full snapshot of the requested
     * window (not a delta), mirroring {@link #buildEmailMatches}. {@code days} is the client's local
     * "days back" filter (see {@code FacebookPostsFragment}); null/absent (an old app build, or the
     * scoped {@code /api/sync/facebook-posts} endpoint's default request) falls back to
     * {@link #DEFAULT_FACEBOOK_POSTS_SYNC_DAYS}. Excludes posts soft-deleted since the last snapshot
     * (via the webapp's own delete icon, or via {@link #applyFacebookPostDeletions} above) so a
     * swiped-away post's local {@code pending_delete} row drops out on this sync's full replace, same
     * as {@link #buildLinkedinNotifications} excludes dismissed rows — {@link FacebookPostManager#findRecent}
     * itself stays unfiltered since the Chrome extension's own recent-posts endpoint reuses it and
     * still wants deleted posts included. Also excludes posts hidden via {@link #applyFacebookPostHidden},
     * same drop-out idiom.
     */
    private List<FacebookPostDto> buildFacebookPosts(Integer days) {
        int hours = (days != null && days > 0 ? days : DEFAULT_FACEBOOK_POSTS_SYNC_DAYS) * 24;
        return facebookPostManager.findRecent(hours).stream()
                .filter(p -> !p.isDeleted() && !p.isHidden())
                .map(p -> {
            FacebookPostDto dto = new FacebookPostDto();
            dto.setId(p.getId());
            dto.setGroupName(p.getGroupName());
            dto.setGroupUrl(p.getGroupUrl());
            dto.setAuthor(p.getAuthor());
            dto.setAuthorUrl(p.getAuthorUrl());
            dto.setText(p.getText());
            dto.setPostUrl(p.getPostUrl());
            dto.setPostedAtText(p.getPostedAtText());
            dto.setScrapedAt(formatDateTime(p.getScrapedAt()));
            dto.setRelevanceScore(p.getRelevanceScore());
            dto.setUseful(p.isUseful());
            return dto;
        }).collect(Collectors.toList());
    }

    private List<EmailMatchDto> buildEmailMatches() {
        return matchManager.findAll().stream().map(m -> {
            EmailMatchDto dto = new EmailMatchDto();
            dto.setId(m.getId());
            dto.setJobId(m.getJobId());
            dto.setGmailMessageId(m.getGmailMessageId());
            dto.setSenderEmail(m.getSenderEmail());
            dto.setSenderDomain(m.getSenderDomain());
            dto.setSubject(m.getSubject());
            dto.setSnippet(m.getSnippet());
            dto.setClassification(m.getClassification());
            dto.setClassificationReason(m.getClassificationReason());
            dto.setReceivedAt(formatDateTime(m.getReceivedAt()));
            return dto;
        }).collect(Collectors.toList());
    }

    public VacancyDto toVacancyDto(JobPosting j) {
        VacancyDto dto = new VacancyDto();
        dto.setJobId(j.getJobId());
        dto.setTitle(j.getTitle());
        dto.setCompany(j.getCompany());
        dto.setLocations(j.getLocations());
        dto.setSalary(j.getSalary());
        dto.setSource(j.getSource());
        dto.setSubSource(j.getSubSource());
        dto.setUrl(j.getUrl());
        dto.setSkills(j.getSkillListWithRoleSuffix());
        dto.setDiscoveredAt(formatDateTime(j.getDiscoveredAt()));
        dto.setAppliedAt(j.getAppliedAt() != null ? formatDateTime(j.getAppliedAt()) : null);
        dto.setDismissed(j.isDismissed());
        dto.setRecruiter(j.getRecruiter());
        dto.setLastModifiedAt(j.getLastModifiedAt() != null ? formatDateTime(j.getLastModifiedAt()) : null);
        dto.setDuplicateOf(j.getDuplicateOf());
        dto.setPostedAtLabel(j.getPostedAtLabel());
        dto.setCvMatchScore(j.getCvMatchScore());
        dto.setCvMatchMatches(j.getCvMatchMatches());
        dto.setCvMatchDifferences(j.getCvMatchDifferences());
        dto.setCvMatchComputedAt(j.getCvMatchComputedAt() != null ? formatDateTime(j.getCvMatchComputedAt()) : null);
        dto.setCvMatchVectorScore(j.getCvMatchVectorScore());
        dto.setCvMatchVectorMissingSkills(j.getCvMatchVectorMissingSkills());
        dto.setCvMatchVectorComputedAt(j.getCvMatchVectorComputedAt() != null ? formatDateTime(j.getCvMatchVectorComputedAt()) : null);
        dto.setMarked(j.isMarked());
        dto.setMarkedAt(j.getMarkedAt() != null ? formatDateTime(j.getMarkedAt()) : null);
        dto.setRecommended(j.isRecommended());
        dto.setImported(j.isImported());
        dto.setId(j.getId());
        return dto;
    }

    private LocalDateTime parseDateTime(String s) {
        if (s == null || s.isBlank()) return null;
        try { return LocalDateTime.parse(s, DT_FMT); } catch (Exception e) { return null; }
    }

    private String formatDateTime(LocalDateTime dt) {
        return dt == null ? null : dt.format(DT_FMT);
    }
}

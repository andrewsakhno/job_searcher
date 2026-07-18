package com.jobsearcher.service;

import com.jobsearcher.manager.FilterStateManager;
import com.jobsearcher.manager.GeneratedCvManager;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.NoteManager;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.Note;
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

    private final JobPostingManager jobPostingManager;
    private final NoteManager noteManager;
    private final FilterStateManager filterStateManager;
    private final CvMatchService cvMatchService;
    private final GeneratedCvManager generatedCvManager;

    public SyncService(JobPostingManager jobPostingManager,
                       NoteManager noteManager,
                       FilterStateManager filterStateManager,
                       CvMatchService cvMatchService,
                       GeneratedCvManager generatedCvManager) {
        this.jobPostingManager = jobPostingManager;
        this.noteManager = noteManager;
        this.filterStateManager = filterStateManager;
        this.cvMatchService = cvMatchService;
        this.generatedCvManager = generatedCvManager;
    }

    public SyncResponse sync(SyncRequest request) {
        LocalDateTime lastSyncAt = parseDateTime(request.getLastSyncAt());

        applyVacancyStatusUpdates(request.getVacancyStatusUpdates());
        applyFilterChanges(request.getFilterAdds(), request.getFilterRemoves());
        applyNoteChanges(request.getNoteUpserts(), request.getNoteDeletes());
        applyMarkedChanges(request.getMarkedUpdates());

        LocalDateTime syncedAt = LocalDateTime.now();
        CvMatchService.Thresholds thresholds = cvMatchService.getThresholds();
        return new SyncResponse(
            formatDateTime(syncedAt),
            buildVacancyDelta(lastSyncAt),
            buildRemovedJobIds(lastSyncAt),
            buildFilterEntries(),
            buildNotes(),
            thresholds.green(),
            thresholds.yellowLow(),
            thresholds.yellowHigh(),
            generatedCvManager.findAllJobIds()
        );
    }

    private void applyVacancyStatusUpdates(List<VacancyStatusUpdateDto> updates) {
        if (updates == null || updates.isEmpty()) return;
        for (VacancyStatusUpdateDto u : updates) {
            jobPostingManager.findByJobId(u.getJobId()).ifPresent(job -> {
                boolean changed = false;

                if (u.getAppliedAt() != null && job.getAppliedAt() == null) {
                    job.setAppliedAt(parseDateTime(u.getAppliedAt()));
                    changed = true;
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
                }
            });
        }
    }

    private void applyFilterChanges(List<FilterEntryDto> adds, List<FilterEntryDto> removes) {
        if (removes != null) {
            for (FilterEntryDto r : removes) {
                filterStateManager.deleteByNameAndValue(r.getFilterType(), r.getValue());
            }
        }
        if (adds != null) {
            for (FilterEntryDto a : adds) {
                filterStateManager.addOrUpdateEntry(
                    a.getFilterType(), a.getValue(), a.isPreferred(), parseDateTime(a.getAddedAt()));
            }
        }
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
    private void applyMarkedChanges(List<MarkedUpdateDto> updates) {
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

    private List<VacancyDto> buildVacancyDelta(LocalDateTime since) {
        List<JobPosting> jobs = since == null
            ? jobPostingManager.findAll()
            : jobPostingManager.findSyncDelta(since);
        return jobs.stream().map(this::toVacancyDto).collect(Collectors.toList());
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

    private VacancyDto toVacancyDto(JobPosting j) {
        VacancyDto dto = new VacancyDto();
        dto.setJobId(j.getJobId());
        dto.setTitle(j.getTitle());
        dto.setCompany(j.getCompany());
        dto.setLocations(j.getLocations());
        dto.setSalary(j.getSalary());
        dto.setSource(j.getSource());
        dto.setUrl(j.getUrl());
        dto.setSkills(j.getSkillList());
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
        dto.setMarked(j.isMarked());
        dto.setMarkedAt(j.getMarkedAt() != null ? formatDateTime(j.getMarkedAt()) : null);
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

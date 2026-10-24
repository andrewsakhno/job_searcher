package com.jobsearcher.sync;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.service.SyncService;
import com.jobsearcher.web.sync.MarkedUpdateDto;
import com.jobsearcher.web.sync.VacancyDto;
import com.jobsearcher.web.sync.VacancyStatusUpdateDto;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Syncs {@code job_postings} as the {@code "vacancy"} entity, keyed by the string {@code job_id}. */
@Component
public class VacancySyncAdapter implements SyncEntityAdapter {

    public static final String ENTITY = "vacancy";

    /** Always present in a snapshot, even a partial one: the key itself plus bookkeeping the device stores verbatim. */
    private static final Set<String> ALWAYS_FIELDS = Set.of("jobId", "id", "lastModifiedAt");

    private static final Map<String, String> COLUMN_TO_FIELD = Map.ofEntries(
            Map.entry("title", "title"),
            Map.entry("company", "company"),
            Map.entry("url", "url"),
            Map.entry("source", "source"),
            Map.entry("sub_source", "subSource"),
            Map.entry("salary", "salary"),
            Map.entry("discovered_at", "discoveredAt"),
            Map.entry("recruiter", "recruiter"),
            Map.entry("applied_at", "appliedAt"),
            Map.entry("dismissed", "dismissed"),
            Map.entry("duplicate_of", "duplicateOf"),
            Map.entry("posted_at_label", "postedAtLabel"),
            Map.entry("cv_match_score", "cvMatchScore"),
            Map.entry("cv_match_matches", "cvMatchMatches"),
            Map.entry("cv_match_differences", "cvMatchDifferences"),
            Map.entry("cv_match_computed_at", "cvMatchComputedAt"),
            Map.entry("cv_match_vector_score", "cvMatchVectorScore"),
            Map.entry("cv_match_vector_missing_skills", "cvMatchVectorMissingSkills"),
            Map.entry("cv_match_vector_computed_at", "cvMatchVectorComputedAt"),
            Map.entry("marked", "marked"),
            Map.entry("marked_at", "markedAt"),
            Map.entry("recommended", "recommended"),
            // Server-only (not in DEVICE_WRITABLE): set by the MCP vacancy_set_imported tool, one-way to Android.
            Map.entry("imported", "imported"),
            Map.entry("id", "id"));

    private static final Set<String> ALL_FIELDS;
    static {
        Set<String> all = new HashSet<>(COLUMN_TO_FIELD.values());
        all.addAll(ALWAYS_FIELDS);
        all.add("locations");
        all.add("skills");
        ALL_FIELDS = Set.copyOf(all);
    }

    private static final Set<String> DEVICE_WRITABLE = Set.of("dismissed", "appliedAt", "recruiter", "marked", "markedAt", "recommended");

    // Nulls must survive the conversion: a partial record clearing a field is an explicit null.
    private final ObjectMapper mapper = new ObjectMapper().setSerializationInclusion(JsonInclude.Include.ALWAYS);

    private final JobPostingManager jobPostingManager;
    private final SyncService syncService;

    public VacancySyncAdapter(JobPostingManager jobPostingManager, SyncService syncService) {
        this.jobPostingManager = jobPostingManager;
        this.syncService = syncService;
    }

    @Override public String entity() { return ENTITY; }
    @Override public String table() { return "job_postings"; }
    @Override public String keyColumn() { return "job_id"; }
    @Override public Set<String> syncedColumns() { return COLUMN_TO_FIELD.keySet(); }
    @Override public Set<String> allFields() { return ALL_FIELDS; }
    @Override public Set<String> deviceWritableFields() { return DEVICE_WRITABLE; }

    @Override
    public Map<String, String> companionFields() {
        return Map.of("markedAt", "marked");
    }

    @Override
    public Set<String> fieldsForColumn(String column) {
        String field = COLUMN_TO_FIELD.get(column);
        return field != null ? Set.of(field) : Set.of();
    }

    @Override
    public Optional<Map<String, Object>> snapshot(String key, Set<String> fields) {
        return jobPostingManager.findByJobId(key).map(j -> restrict(toMap(syncService.toVacancyDto(j)), fields));
    }

    @Override
    public Map<String, Map<String, Object>> snapshots(Collection<String> keys) {
        Set<String> wanted = new HashSet<>(keys);
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        jobPostingManager.findAll().forEach(j -> {
            if (wanted.contains(j.getJobId())) {
                result.put(j.getJobId(), toMap(syncService.toVacancyDto(j)));
            }
        });
        return result;
    }

    @Override
    public List<String> visibleKeys(Map<String, String> params) {
        return jobPostingManager.findAllJobIds();
    }

    /**
     * Reuses the legacy apply paths so the monotonic dismiss/apply, newer-wins marked and clear-only
     * recommended semantics stay in one place.
     */
    @Override
    public void applyIncoming(String key, Map<String, Object> fields) {
        VacancyStatusUpdateDto status = new VacancyStatusUpdateDto();
        status.setJobId(key);
        boolean hasStatus = false;
        if (Boolean.TRUE.equals(fields.get("dismissed"))) {
            status.setDismissed(true);
            hasStatus = true;
        }
        if (fields.get("appliedAt") instanceof String applied && !applied.isBlank()) {
            status.setAppliedAt(applied);
            hasStatus = true;
        }
        if (fields.get("recruiter") instanceof String recruiter && !recruiter.isBlank()) {
            status.setRecruiter(recruiter);
            hasStatus = true;
        }
        if (hasStatus) syncService.applyVacancyStatusUpdates(List.of(status));

        if (fields.get("marked") instanceof Boolean marked && fields.get("markedAt") instanceof String markedAt) {
            MarkedUpdateDto dto = new MarkedUpdateDto();
            dto.setJobId(key);
            dto.setMarked(marked);
            dto.setMarkedAt(markedAt);
            syncService.applyMarkedChanges(List.of(dto));
        }

        if (Boolean.FALSE.equals(fields.get("recommended"))) {
            syncService.applyRecommendedClears(List.of(key));
        }
    }

    private Map<String, Object> toMap(VacancyDto dto) {
        return mapper.convertValue(dto, new TypeReference<LinkedHashMap<String, Object>>() {});
    }

    private Map<String, Object> restrict(Map<String, Object> full, Set<String> fields) {
        if (fields == null) return full;
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : full.entrySet()) {
            if (fields.contains(e.getKey()) || ALWAYS_FIELDS.contains(e.getKey())) out.put(e.getKey(), e.getValue());
        }
        return out;
    }
}

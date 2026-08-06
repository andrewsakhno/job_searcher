package com.jobsearcher.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import org.hibernate.annotations.BatchSize;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

@Entity
@Table(name = "job_postings", indexes = {
    @Index(name = "idx_jp_discovered_at", columnList = "discovered_at"),
    @Index(name = "idx_jp_company", columnList = "company"),
    @Index(name = "idx_jp_source", columnList = "source")
})
public class JobPosting {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "job_id")
    private String jobId;

    private String title;
    private String company;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "vacancy_locations",
                     joinColumns = @JoinColumn(name = "job_id"),
                     indexes = @Index(name = "idx_vl_job_id", columnList = "job_id"))
    @Column(name = "location")
    @BatchSize(size = 50)
    private List<String> locations = new ArrayList<>();

    @Column(length = 1000)
    private String url;

    private String source;
    private String salary;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "vacancy_skills",
                     joinColumns = @JoinColumn(name = "job_id"),
                     indexes = @Index(name = "idx_vs_job_id", columnList = "job_id"))
    @Column(name = "skill")
    @BatchSize(size = 50)
    private List<String> skillList = new ArrayList<>();

    @Column(name = "discovered_at")
    private LocalDateTime discoveredAt;

    private boolean notified;

    private String recruiter;

    @Column(columnDefinition = "TEXT")
    @JsonIgnore
    private String description;

    /**
     * Plain column on {@code job_postings}, not a {@code @SecondaryTable} — see {@link
     * AppliedVacancy} for why the applied-history snapshot lives in an independent table instead.
     */
    @Column(name = "applied_at")
    private LocalDateTime appliedAt;

    @Column(columnDefinition = "boolean")
    private Boolean dismissed;

    @Column(name = "duplicate_of")
    private String duplicateOf;

    @Enumerated(EnumType.STRING)
    @Column(name = "job_type")
    private JobType jobType;

    @Column(name = "posted_at_label")
    private String postedAtLabel;

    @Column(name = "last_modified_at")
    private LocalDateTime lastModifiedAt;

    @Column(name = "cv_match_score")
    private Integer cvMatchScore;

    @Column(name = "cv_match_matches", columnDefinition = "TEXT")
    private String cvMatchMatches;

    @Column(name = "cv_match_differences", columnDefinition = "TEXT")
    private String cvMatchDifferences;

    /**
     * The discrete skills/technologies the vacancy asks for, as extracted by the same CV-match LLM
     * call that produces {@link #cvMatchMatches}/{@link #cvMatchDifferences} — deliberately NOT
     * filtered by what the candidate's CV already covers, so the frontend can offer an "interview me
     * about this skill" capture for every one of them (see {@code cv-match.js}).
     */
    @Column(name = "cv_match_required_skills", columnDefinition = "TEXT")
    private String cvMatchRequiredSkills;

    @Column(name = "cv_match_computed_at")
    private LocalDateTime cvMatchComputedAt;

    /**
     * The exact full prompt sent to the LLM on the most recent score computation (template + injection
     * guard + CV key points + title + wrapped description, i.e. {@code CvMatchService.buildPrompt}).
     * Always overwritten on every computation, parse success or not — unlike
     * {@link #cvMatchDifferences}, which only holds raw text on a parse failure. Kept so a bad answer
     * can later be captured as a LoRA fine-tuning example (`llm_training_examples`) without
     * recomputing the prompt and risking drift from a since-edited template/CV.
     */
    @Column(name = "cv_match_last_prompt", columnDefinition = "TEXT")
    private String cvMatchLastPrompt;

    /** The raw LLM response text of the most recent computation, before any code-fence stripping/JSON parsing. Always set, parse success or not — see {@link #cvMatchLastPrompt}. */
    @Column(name = "cv_match_last_raw_response", columnDefinition = "TEXT")
    private String cvMatchLastRawResponse;

    /** {@code LlmProvider} name of the engine that produced {@link #cvMatchLastRawResponse} (e.g. {@code OLLAMA}/{@code GEMINI}). */
    @Column(name = "cv_match_last_provider")
    private String cvMatchLastProvider;

    /** The model that <em>actually</em> answered (e.g. {@code gemma2:2b}) — the cascade's landing model, not necessarily the requested one (see {@code LLMAbstractEngine.submitFromWithModel}). */
    @Column(name = "cv_match_last_model")
    private String cvMatchLastModel;

    @Column(columnDefinition = "boolean")
    private Boolean marked;

    @Column(name = "marked_at")
    private LocalDateTime markedAt;

    /** Set once, the moment the "Flow" auto-apply button is clicked — persists even if the extension never finishes. */
    @Column(name = "flow_started_at")
    private LocalDateTime flowStartedAt;

    /** {@code null} | {@code "IN_PROGRESS"} | {@code "NEEDS_INPUT"} | {@code "DONE"} — driven entirely by the Chrome extension's flow orchestration in {@code background.js}. */
    @Column(name = "flow_status")
    private String flowStatus;

    /**
     * Null means "not yet sent to the Android app in a sync response"; set to the send time once
     * included in a {@code SyncResponse} (see {@code SyncService.buildVacancyDelta}). Distinct
     * from {@link #androidSyncedAt} (Android's confirmed receipt) — a row can be delivered but not
     * yet synced while its ack is in flight.
     */
    @Column(name = "android_delivered_at")
    private LocalDateTime androidDeliveredAt;

    /**
     * Null means "not yet confirmed applied by the Android app"; set once Android acks the jobId
     * in a later {@code SyncRequest} (see {@code JobPostingRepository.confirmAndroidSynced}). The
     * Android delta query filters on this flag being null rather than on any wall-clock cursor, so
     * a row becomes eligible the instant its insert/update transaction commits — no race with
     * concurrent scraper transactions (see {@link #markPendingAndroidSync()}).
     */
    @Column(name = "android_synced_at")
    private LocalDateTime androidSyncedAt;

    @Column(name = "user_id")
    private String userId = DefaultUser.ID;

    public JobPosting() {}

    /**
     * Any create or field change marks the row as needing (re)delivery to Android — this cancels
     * both an unconfirmed sync and an in-flight delivery whose ack hasn't arrived yet, so a stale
     * ack for the pre-change content can't wrongly confirm it (see
     * {@code JobPostingRepository.confirmAndroidSynced}). Bulk-marking a row as delivered/synced
     * is done via JPQL {@code UPDATE}s, which bypass entity lifecycle callbacks entirely — so they
     * aren't undone by this hook.
     */
    @PrePersist
    @PreUpdate
    private void markPendingAndroidSync() {
        this.androidSyncedAt = null;
        this.androidDeliveredAt = null;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getJobId() { return jobId; }
    public void setJobId(String jobId) { this.jobId = jobId; }

    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }

    public String getCompany() { return company; }
    public void setCompany(String company) { this.company = company; }

    public List<String> getLocations() { return locations; }
    public void setLocations(List<String> locations) { this.locations = locations; }

    public String getLocationString() {
        return locations == null || locations.isEmpty() ? null : String.join(", ", locations);
    }

    public String getUrl() { return url; }
    public void setUrl(String url) { this.url = url; }

    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }

    public String getSalary() { return salary; }
    public void setSalary(String salary) { this.salary = salary; }

    public LocalDateTime getDiscoveredAt() { return discoveredAt; }
    public void setDiscoveredAt(LocalDateTime discoveredAt) { this.discoveredAt = discoveredAt; }

    @Transient
    @JsonProperty("discoveredEpochMs")
    public Long getDiscoveredEpochMs() {
        return discoveredAt == null ? null
            : discoveredAt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    public boolean isNotified() { return notified; }
    public void setNotified(boolean notified) { this.notified = notified; }

    public String getRecruiter() { return recruiter; }
    public void setRecruiter(String recruiter) { this.recruiter = recruiter; }

    public List<String> getSkillList() { return skillList; }

    public String getSkills() {
        return skillList == null || skillList.isEmpty() ? null : String.join(", ", skillList);
    }

    public void setSkills(String csv) {
        if (skillList == null) skillList = new ArrayList<>();
        else skillList.clear();
        if (csv != null && !csv.isBlank()) {
            Arrays.stream(csv.split(","))
                .map(String::trim).filter(s -> !s.isBlank())
                .forEach(skillList::add);
        }
    }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    public boolean isApplied() { return appliedAt != null; }
    public LocalDateTime getAppliedAt() { return appliedAt; }
    public void setAppliedAt(LocalDateTime appliedAt) { this.appliedAt = appliedAt; }

    @Transient
    @JsonProperty("appliedAtLabel")
    public String getAppliedAtLabel() {
        return appliedAt == null ? null
            : appliedAt.format(DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm"));
    }

    public boolean isDismissed() { return Boolean.TRUE.equals(dismissed); }
    public void setDismissed(Boolean dismissed) { this.dismissed = dismissed; }

    public boolean isMarked() { return Boolean.TRUE.equals(marked); }
    public void setMarked(Boolean marked) { this.marked = marked; }

    public LocalDateTime getMarkedAt() { return markedAt; }
    public void setMarkedAt(LocalDateTime markedAt) { this.markedAt = markedAt; }

    public boolean isFlowStarted() { return flowStartedAt != null; }
    public LocalDateTime getFlowStartedAt() { return flowStartedAt; }
    public void setFlowStartedAt(LocalDateTime flowStartedAt) { this.flowStartedAt = flowStartedAt; }

    public String getFlowStatus() { return flowStatus; }
    public void setFlowStatus(String flowStatus) { this.flowStatus = flowStatus; }

    public LocalDateTime getAndroidSyncedAt() { return androidSyncedAt; }
    public void setAndroidSyncedAt(LocalDateTime androidSyncedAt) { this.androidSyncedAt = androidSyncedAt; }

    public LocalDateTime getAndroidDeliveredAt() { return androidDeliveredAt; }
    public void setAndroidDeliveredAt(LocalDateTime androidDeliveredAt) { this.androidDeliveredAt = androidDeliveredAt; }

    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }

    public String getDuplicateOf() { return duplicateOf; }
    public void setDuplicateOf(String duplicateOf) { this.duplicateOf = duplicateOf; }

    public JobType getJobType() { return jobType; }
    public void setJobType(JobType jobType) { this.jobType = jobType; }

    public String getPostedAtLabel() { return postedAtLabel; }
    public void setPostedAtLabel(String postedAtLabel) { this.postedAtLabel = postedAtLabel; }

    public LocalDateTime getLastModifiedAt() { return lastModifiedAt; }
    public void setLastModifiedAt(LocalDateTime lastModifiedAt) { this.lastModifiedAt = lastModifiedAt; }

    public Integer getCvMatchScore() { return cvMatchScore; }
    public void setCvMatchScore(Integer cvMatchScore) { this.cvMatchScore = cvMatchScore; }

    public LocalDateTime getCvMatchComputedAt() { return cvMatchComputedAt; }
    public void setCvMatchComputedAt(LocalDateTime cvMatchComputedAt) { this.cvMatchComputedAt = cvMatchComputedAt; }

    // The two TEXT capture fields are @JsonIgnore'd: the vacancies list serializes JobPosting rows
    // wholesale, and a full prompt + raw response per row would bloat that payload enormously. The
    // retrain UI reads them through /api/retrain/* instead. Provider/model are small, so they stay
    // visible — enough for the frontend to tell whether a job has a capturable answer.
    @JsonIgnore
    public String getCvMatchLastPrompt() { return cvMatchLastPrompt; }
    public void setCvMatchLastPrompt(String cvMatchLastPrompt) { this.cvMatchLastPrompt = cvMatchLastPrompt; }

    @JsonIgnore
    public String getCvMatchLastRawResponse() { return cvMatchLastRawResponse; }
    public void setCvMatchLastRawResponse(String cvMatchLastRawResponse) { this.cvMatchLastRawResponse = cvMatchLastRawResponse; }

    public String getCvMatchLastProvider() { return cvMatchLastProvider; }
    public void setCvMatchLastProvider(String cvMatchLastProvider) { this.cvMatchLastProvider = cvMatchLastProvider; }

    public String getCvMatchLastModel() { return cvMatchLastModel; }
    public void setCvMatchLastModel(String cvMatchLastModel) { this.cvMatchLastModel = cvMatchLastModel; }

    @JsonIgnore
    public String getCvMatchMatchesRaw() { return cvMatchMatches; }
    public void setCvMatchMatchesRaw(String cvMatchMatches) { this.cvMatchMatches = cvMatchMatches; }

    @JsonIgnore
    public String getCvMatchDifferencesRaw() { return cvMatchDifferences; }
    public void setCvMatchDifferencesRaw(String cvMatchDifferences) { this.cvMatchDifferences = cvMatchDifferences; }

    @Transient
    @JsonProperty("cvMatchMatches")
    public List<String> getCvMatchMatches() {
        return splitLines(cvMatchMatches);
    }

    public void setCvMatchMatches(List<String> matches) {
        this.cvMatchMatches = joinLines(matches);
    }

    @Transient
    @JsonProperty("cvMatchDifferences")
    public List<String> getCvMatchDifferences() {
        return splitLines(cvMatchDifferences);
    }

    public void setCvMatchDifferences(List<String> differences) {
        this.cvMatchDifferences = joinLines(differences);
    }

    @JsonIgnore
    public String getCvMatchRequiredSkillsRaw() { return cvMatchRequiredSkills; }
    public void setCvMatchRequiredSkillsRaw(String cvMatchRequiredSkills) { this.cvMatchRequiredSkills = cvMatchRequiredSkills; }

    @Transient
    @JsonProperty("cvMatchRequiredSkills")
    public List<String> getCvMatchRequiredSkills() {
        return splitLines(cvMatchRequiredSkills);
    }

    public void setCvMatchRequiredSkills(List<String> requiredSkills) {
        this.cvMatchRequiredSkills = joinLines(requiredSkills);
    }

    private static List<String> splitLines(String text) {
        if (text == null || text.isBlank()) return List.of();
        return Arrays.stream(text.split("\n"))
                .map(String::trim).filter(s -> !s.isBlank())
                .toList();
    }

    private static String joinLines(List<String> lines) {
        return lines == null || lines.isEmpty() ? null : String.join("\n", lines);
    }
}

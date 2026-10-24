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
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import org.hibernate.annotations.BatchSize;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

@Entity
@Table(name = "job_postings", indexes = {
    @Index(name = "idx_jp_discovered_at", columnList = "discovered_at"),
    @Index(name = "idx_jp_company", columnList = "company"),
    @Index(name = "idx_jp_source", columnList = "source")
})
public class JobPosting {

    static final int MAX_LOCATION_LENGTH = 500;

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
    @Column(name = "location", length = MAX_LOCATION_LENGTH)
    @BatchSize(size = 50)
    private List<String> locations = new ArrayList<>();

    @Column(length = 1000)
    private String url;

    private String source;

    /**
     * {@link #url}'s host (e.g. {@code careers.hellofresh.com}, {@code pl.whatjobs.com}) — currently
     * only populated by {@code FreeHireScraperService}, since FreeHire is an aggregator whose own
     * {@code url} always points at the external board a posting was actually pulled from rather than
     * at freehire.dev itself. {@link #source} stays the scraper that discovered the row (e.g.
     * "FreeHire"); this field is the finer-grained "which site did this really come from", exposed to
     * the UI as its own smart-filter column so postings can be included/excluded per origin board.
     * When the {@code url} is missing/unparseable, {@code FreeHireScraperService} falls back to the
     * FreeHire API's own {@code source} field (its provider/ATS key, e.g. {@code greenhouse},
     * {@code erecruiter}) instead of leaving this null.
     */
    @Column(name = "sub_source")
    private String subSource;

    private String salary;

    /**
     * Many-to-one against the standing skill vocabulary ({@link Skill}, table {@code skills}) rather
     * than a plain string per row: several vacancies share one {@link Skill} row instead of each
     * repeating the same text. Deleting/archiving a vacancy only ever removes its
     * {@code vacancy_skills} link row — the {@link Skill} itself (and hence the vocabulary used for
     * canonicalization and future description-text matching for scrapers without explicit skill
     * data) is never touched. No cascade: entities here must already be persisted (see {@code
     * SkillCanonicalizationService#resolveSkills}) before being attached, so a never-seen-before name
     * can't be inserted twice by two jobs in the same batch.
     */
    @ManyToMany(fetch = FetchType.EAGER)
    @JoinTable(name = "vacancy_skills",
              joinColumns = @JoinColumn(name = "job_id"),
              inverseJoinColumns = @JoinColumn(name = "skill_id"),
              indexes = @Index(name = "idx_vs_job_id", columnList = "job_id"))
    @BatchSize(size = 50)
    private List<Skill> skills = new ArrayList<>();

    /**
     * Broad source-side job categories (e.g. InHire's "roles" taxonomy — "non_it_sales"), kept
     * separate from {@link #skills} so a category never masquerades as a technical skill in
     * skill-gap/distinct-skills queries. See {@code InhireScraperService#extractRoles}.
     */
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "vacancy_roles",
                     joinColumns = @JoinColumn(name = "job_id"),
                     indexes = @Index(name = "idx_vr_job_id", columnList = "job_id"))
    @Column(name = "role")
    @BatchSize(size = 50)
    private List<String> roleList = new ArrayList<>();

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

    /** {@code true} when {@link #cvMatchScore} (and matches/differences/requiredSkills) came from {@code VacancyScoreCacheService}'s semantic cache — a similar vacancy already scored by the LLM — rather than a fresh LLM call on this vacancy's own description. The `/vacancies` score badge marks this distinctly so it doesn't read as a "live" per-vacancy judgment. */
    @Column(name = "cv_match_from_cache")
    private Boolean cvMatchFromCache;

    /** {@code VectorMatchService}'s free, LLM-generation-free % match — structured {@code skills} tags only, no prompt involved. Independent of {@link #cvMatchScore} (that one's the fuller LLM-scored path); a job can carry either, both, or neither. */
    @Column(name = "cv_match_vector_score")
    private Integer cvMatchVectorScore;

    /** Vacancy skill tags with no candidate skill embedding within {@code VectorMatchService}'s threshold — see {@link #cvMatchVectorScore}. */
    @Column(name = "cv_match_vector_missing_skills", columnDefinition = "TEXT")
    private String cvMatchVectorMissingSkills;

    @Column(name = "cv_match_vector_computed_at")
    private LocalDateTime cvMatchVectorComputedAt;

    /** {@code VectorMatchService.ALGO_VERSION} at the time this score was computed — lets {@code VectorMatchRescoreScheduler} find and refresh rows scored under an older matching algorithm/alias list. */
    @Column(name = "cv_match_vector_algo_version")
    private Integer cvMatchVectorAlgoVersion;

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

    /** -100..100: how much more (positive) or less (negative) demanding this vacancy is versus the candidate's prior application(s) at the same company — {@code VacancyDeviationService}. */
    @Column(name = "deviation_score")
    private Integer deviationScore;

    @Column(name = "deviation_summary", columnDefinition = "TEXT")
    private String deviationSummary;

    /** The full structured comparison ({@code techStackChanges}/{@code experienceLevel}/{@code responsibilitiesChanges}/{@code conditionsAndBenefits}) as JSON text, rendered by the deviation modal. */
    @Column(name = "deviation_result_json", columnDefinition = "TEXT")
    private String deviationResultJson;

    /** Title of the previously-applied vacancy at this company the LLM anchored its comparison on. */
    @Column(name = "deviation_compared_title")
    private String deviationComparedTitle;

    @Column(name = "deviation_computed_at")
    private LocalDateTime deviationComputedAt;

    @Column(name = "deviation_last_prompt", columnDefinition = "TEXT")
    private String deviationLastPrompt;

    @Column(name = "deviation_last_raw_response", columnDefinition = "TEXT")
    private String deviationLastRawResponse;

    @Column(name = "deviation_last_provider")
    private String deviationLastProvider;

    @Column(name = "deviation_last_model")
    private String deviationLastModel;

    @Column(columnDefinition = "boolean")
    private Boolean marked;

    @Column(name = "marked_at")
    private LocalDateTime markedAt;

    /**
     * "Recommended" flag — set only by an external model through the MCP {@code vacancy_set_recommended}
     * tool, never by a UI toggle; the user can only clear it (webapp icon click / Android clear sync).
     * Nullable on purpose (see ddl-auto note: new NOT NULL columns on a populated table never get added).
     */
    @Column(columnDefinition = "boolean")
    private Boolean recommended;

    /**
     * When {@link #recommended} last turned true — stamped by {@link #setRecommended}, read by
     * {@code RecommendedExpiryService} to auto-clear stale flags. Null on a recommended row means
     * "flagged before this column existed" (the service stamps it on its first pass).
     */
    @Column(name = "recommended_at")
    private LocalDateTime recommendedAt;

    /**
     * "Imported" flag — set only by an external model through the MCP {@code vacancy_set_imported} tool;
     * display-only (icon) and synced one-way to Android. Nullable for the same ddl-auto reason as {@link #recommended}.
     */
    @Column(columnDefinition = "boolean")
    private Boolean imported;

    /** Set once, the moment the "Flow" auto-apply button is clicked — persists even if the extension never finishes. */
    @Column(name = "flow_started_at")
    private LocalDateTime flowStartedAt;

    /** {@code null} | {@code "IN_PROGRESS"} | {@code "NEEDS_INPUT"} | {@code "DONE"} — driven entirely by the Chrome extension's flow orchestration in {@code background.js}. */
    @Column(name = "flow_status")
    private String flowStatus;

    /**
     * The row's {@link #lastModifiedAt} value as of the last time it was actually sent to Android
     * in a {@code SyncResponse} (see {@code SyncService.buildVacancyDelta} /
     * {@code JobPostingRepository.markAndroidDelivered}) — a content version marker, not a boolean
     * flag. Null means never delivered. Distinct from {@link #androidSyncedAt} (Android's confirmed
     * receipt of that version) — a row can be delivered but not yet synced while its ack is in flight.
     */
    @Column(name = "android_delivered_at")
    private LocalDateTime androidDeliveredAt;

    /**
     * The {@link #lastModifiedAt} version Android has confirmed receiving, copied from
     * {@link #androidDeliveredAt} once Android acks the jobId in a later {@code SyncRequest} — but
     * only if {@code androidDeliveredAt >= lastModifiedAt} at ack time (see
     * {@code JobPostingRepository.confirmAndroidSynced}); a row changed again after delivery but
     * before the ack arrived is left with a stale ack that's correctly ignored, since
     * {@code lastModifiedAt} has since moved past what was actually delivered. The Android delta
     * query (see {@code JobPostingRepository.findPendingAndroidSync}) compares this against
     * {@link #lastModifiedAt} directly rather than relying on a flag some Java write path has to
     * remember to reset: {@code last_modified_at} is kept current for *any* write to this row —
     * including ones that bypass the entity entirely (raw SQL, another process) — by a Postgres
     * trigger (see {@code JobPostingSyncTriggerService}), so a row can never silently drift out of
     * sync just because it changed through something other than {@code JobPosting#save()}.
     */
    @Column(name = "android_synced_at")
    private LocalDateTime androidSyncedAt;

    @Column(name = "user_id")
    private String userId = DefaultUser.ID;

    /** Liveness of {@link #url}, kept fresh by {@code LinkCheckerService} — drives the title-column status icon. */
    @Enumerated(EnumType.STRING)
    @Column(name = "link_status")
    private LinkStatus linkStatus = LinkStatus.UNKNOWN;

    @Column(name = "link_checked_at")
    private LocalDateTime linkCheckedAt;

    /** Last {@code DescriptionBackfillScheduler} attempt to fetch a missing description; throttles retries of rows whose source never yields one. */
    @Column(name = "description_fetch_attempted_at")
    @JsonIgnore
    private LocalDateTime descriptionFetchAttemptedAt;

    public JobPosting() {}

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getJobId() { return jobId; }
    public void setJobId(String jobId) { this.jobId = jobId; }

    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }

    public String getCompany() { return company; }
    public void setCompany(String company) { this.company = company; }

    public List<String> getLocations() { return locations; }

    /**
     * Scraped location text is free-form and occasionally arrives as one long
     * eligibility list (e.g. Remotive's candidate_required_location); truncate
     * defensively so a single oversized entry can't fail the whole batch insert.
     */
    public void setLocations(List<String> locations) {
        this.locations = locations == null ? new ArrayList<>() : locations.stream()
                .map(l -> l != null && l.length() > MAX_LOCATION_LENGTH ? l.substring(0, MAX_LOCATION_LENGTH) : l)
                .collect(Collectors.toCollection(ArrayList::new));
    }

    public String getLocationString() {
        return locations == null || locations.isEmpty() ? null : String.join(", ", locations);
    }

    public String getUrl() { return url; }
    public void setUrl(String url) { this.url = url; }

    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }

    public String getSubSource() { return subSource; }
    public void setSubSource(String subSource) { this.subSource = subSource; }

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

    /** Already-persisted {@link Skill} references — used by persistence paths after resolution (see {@code SkillCanonicalizationService}). */
    public List<Skill> getSkillEntities() { return skills; }

    /** Attaches already-resolved/persisted {@link Skill} entities. Never call with transient (unsaved) skills. */
    public void setSkillEntities(List<Skill> skills) { this.skills = skills; }

    public String getSkills() {
        return skills == null || skills.isEmpty() ? null
            : skills.stream().map(Skill::getName).collect(java.util.stream.Collectors.joining(", "));
    }

    /**
     * Plain CSV round-trip for scrapers and the staging-table CSV columns — builds transient
     * (unsaved) {@link Skill} holders, fine for in-memory/staging use but never for a JobPosting
     * about to be {@code save()}d directly (use {@link #setSkillEntities} with resolved entities
     * instead, or the transient names will each try to insert their own {@code skills} row).
     */
    public void setSkills(String csv) {
        skills = new ArrayList<>();
        if (csv != null && !csv.isBlank()) {
            Arrays.stream(csv.split(","))
                .map(String::trim).filter(s -> !s.isBlank())
                .map(Skill::new)
                .forEach(skills::add);
        }
    }

    public List<String> getRoleList() { return roleList; }

    public String getRoles() {
        return roleList == null || roleList.isEmpty() ? null : String.join(", ", roleList);
    }

    public void setRoles(String csv) {
        if (roleList == null) roleList = new ArrayList<>();
        else roleList.clear();
        if (csv != null && !csv.isBlank()) {
            Arrays.stream(csv.split(","))
                .map(String::trim).filter(s -> !s.isBlank())
                .forEach(roleList::add);
        }
    }

    /**
     * {@link #skills} + {@link #roleList} merged, each role suffixed {@code ":role"} — the legacy
     * wire shape the Android app still expects (a single skill-shaped list), kept so the Android
     * client needs no changes while the DB itself keeps skills and roles separate.
     */
    @Transient
    @JsonIgnore
    public List<String> getSkillListWithRoleSuffix() {
        List<String> skillNames = skills == null ? List.of()
            : skills.stream().map(Skill::getName).toList();
        if (roleList == null || roleList.isEmpty()) return skillNames;
        List<String> merged = new ArrayList<>(skillNames);
        roleList.forEach(r -> merged.add(r + ":role"));
        return merged;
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

    public boolean isRecommended() { return Boolean.TRUE.equals(recommended); }
    public void setRecommended(Boolean recommended) {
        boolean turningOn = Boolean.TRUE.equals(recommended) && !isRecommended();
        this.recommended = recommended;
        if (turningOn) this.recommendedAt = LocalDateTime.now();
        else if (!Boolean.TRUE.equals(recommended)) this.recommendedAt = null;
    }
    public LocalDateTime getRecommendedAt() { return recommendedAt; }
    public boolean isImported() { return Boolean.TRUE.equals(imported); }
    public void setImported(Boolean imported) { this.imported = imported; }
    public void setRecommendedAt(LocalDateTime recommendedAt) { this.recommendedAt = recommendedAt; }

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

    public LinkStatus getLinkStatus() { return linkStatus; }
    public void setLinkStatus(LinkStatus linkStatus) { this.linkStatus = linkStatus; }

    public LocalDateTime getLinkCheckedAt() { return linkCheckedAt; }
    public void setLinkCheckedAt(LocalDateTime linkCheckedAt) { this.linkCheckedAt = linkCheckedAt; }

    public LocalDateTime getDescriptionFetchAttemptedAt() { return descriptionFetchAttemptedAt; }
    public void setDescriptionFetchAttemptedAt(LocalDateTime descriptionFetchAttemptedAt) { this.descriptionFetchAttemptedAt = descriptionFetchAttemptedAt; }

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

    public Boolean getCvMatchFromCache() { return cvMatchFromCache; }
    public void setCvMatchFromCache(Boolean cvMatchFromCache) { this.cvMatchFromCache = cvMatchFromCache; }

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

    public Integer getCvMatchVectorScore() { return cvMatchVectorScore; }
    public void setCvMatchVectorScore(Integer cvMatchVectorScore) { this.cvMatchVectorScore = cvMatchVectorScore; }

    @JsonIgnore
    public String getCvMatchVectorMissingSkillsRaw() { return cvMatchVectorMissingSkills; }
    public void setCvMatchVectorMissingSkillsRaw(String cvMatchVectorMissingSkills) { this.cvMatchVectorMissingSkills = cvMatchVectorMissingSkills; }

    @Transient
    @JsonProperty("cvMatchVectorMissingSkills")
    public List<String> getCvMatchVectorMissingSkills() {
        return splitLines(cvMatchVectorMissingSkills);
    }

    public void setCvMatchVectorMissingSkills(List<String> missingSkills) {
        this.cvMatchVectorMissingSkills = joinLines(missingSkills);
    }

    public LocalDateTime getCvMatchVectorComputedAt() { return cvMatchVectorComputedAt; }
    public void setCvMatchVectorComputedAt(LocalDateTime cvMatchVectorComputedAt) { this.cvMatchVectorComputedAt = cvMatchVectorComputedAt; }

    public Integer getCvMatchVectorAlgoVersion() { return cvMatchVectorAlgoVersion; }
    public void setCvMatchVectorAlgoVersion(Integer cvMatchVectorAlgoVersion) { this.cvMatchVectorAlgoVersion = cvMatchVectorAlgoVersion; }

    public Integer getDeviationScore() { return deviationScore; }
    public void setDeviationScore(Integer deviationScore) { this.deviationScore = deviationScore; }

    public String getDeviationSummary() { return deviationSummary; }
    public void setDeviationSummary(String deviationSummary) { this.deviationSummary = deviationSummary; }

    @JsonIgnore
    public String getDeviationResultJson() { return deviationResultJson; }
    public void setDeviationResultJson(String deviationResultJson) { this.deviationResultJson = deviationResultJson; }

    public String getDeviationComparedTitle() { return deviationComparedTitle; }
    public void setDeviationComparedTitle(String deviationComparedTitle) { this.deviationComparedTitle = deviationComparedTitle; }

    public LocalDateTime getDeviationComputedAt() { return deviationComputedAt; }
    public void setDeviationComputedAt(LocalDateTime deviationComputedAt) { this.deviationComputedAt = deviationComputedAt; }

    @JsonIgnore
    public String getDeviationLastPrompt() { return deviationLastPrompt; }
    public void setDeviationLastPrompt(String deviationLastPrompt) { this.deviationLastPrompt = deviationLastPrompt; }

    @JsonIgnore
    public String getDeviationLastRawResponse() { return deviationLastRawResponse; }
    public void setDeviationLastRawResponse(String deviationLastRawResponse) { this.deviationLastRawResponse = deviationLastRawResponse; }

    public String getDeviationLastProvider() { return deviationLastProvider; }
    public void setDeviationLastProvider(String deviationLastProvider) { this.deviationLastProvider = deviationLastProvider; }

    public String getDeviationLastModel() { return deviationLastModel; }
    public void setDeviationLastModel(String deviationLastModel) { this.deviationLastModel = deviationLastModel; }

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

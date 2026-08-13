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

@Entity
@Table(name = "archived_vacancies", indexes = {
    @Index(name = "idx_av_job_id", columnList = "job_id")
})
public class ArchivedJobPosting {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "job_id")
    private String jobId;

    private String title;
    private String company;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "archived_vacancy_locations",
                     joinColumns = @JoinColumn(name = "job_id"),
                     indexes = @Index(name = "idx_avl_job_id", columnList = "job_id"))
    @Column(name = "location", length = JobPosting.MAX_LOCATION_LENGTH)
    @BatchSize(size = 50)
    private List<String> locations = new ArrayList<>();

    @Column(length = 1000)
    private String url;

    private String source;
    private String salary;

    /** See {@link JobPosting#getSkillEntities()} — same {@link Skill} rows, reused rather than re-resolved on archive/restore. */
    @ManyToMany(fetch = FetchType.EAGER)
    @JoinTable(name = "archived_vacancy_skills",
              joinColumns = @JoinColumn(name = "job_id"),
              inverseJoinColumns = @JoinColumn(name = "skill_id"),
              indexes = @Index(name = "idx_avs_job_id", columnList = "job_id"))
    @BatchSize(size = 50)
    private List<Skill> skills = new ArrayList<>();

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "archived_vacancy_roles",
                     joinColumns = @JoinColumn(name = "job_id"),
                     indexes = @Index(name = "idx_avr_job_id", columnList = "job_id"))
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

    @Column(name = "archived_at")
    private LocalDateTime archivedAt;

    @Column(name = "user_id")
    private String userId = DefaultUser.ID;

    public ArchivedJobPosting() {}

    public ArchivedJobPosting(JobPosting source) {
        this.archivedAt = LocalDateTime.now();
        this.userId = source.getUserId();
        this.jobId = source.getJobId();
        this.title = source.getTitle();
        this.company = source.getCompany();
        this.locations = new ArrayList<>(source.getLocations() != null ? source.getLocations() : List.of());
        this.url = source.getUrl();
        this.source = source.getSource();
        this.salary = source.getSalary();
        this.skills = new ArrayList<>(source.getSkillEntities() != null ? source.getSkillEntities() : List.of());
        this.setRoles(source.getRoles());
        this.discoveredAt = source.getDiscoveredAt();
        this.notified = source.isNotified();
        this.recruiter = source.getRecruiter();
        this.description = source.getDescription();
        this.appliedAt = source.getAppliedAt();
        this.dismissed = source.isDismissed();
        this.duplicateOf = source.getDuplicateOf();
        this.jobType = source.getJobType();
        this.postedAtLabel = source.getPostedAtLabel();
    }

    public JobPosting toJobPosting() {
        JobPosting j = new JobPosting();
        j.setId(this.id);
        j.setUserId(this.userId);
        j.setJobId(this.jobId);
        j.setTitle(this.title);
        j.setCompany(this.company);
        j.setLocations(new ArrayList<>(this.locations != null ? this.locations : List.of()));
        j.setUrl(this.url);
        j.setSource(this.source);
        j.setSalary(this.salary);
        j.setSkillEntities(new ArrayList<>(this.skills != null ? this.skills : List.of()));
        j.setRoles(this.getRoles());
        j.setDiscoveredAt(this.discoveredAt);
        j.setNotified(this.notified);
        j.setRecruiter(this.recruiter);
        j.setDescription(this.description);
        j.setAppliedAt(this.appliedAt);
        j.setDismissed(this.dismissed);
        j.setDuplicateOf(this.duplicateOf);
        j.setJobType(this.jobType);
        j.setPostedAtLabel(this.postedAtLabel);
        return j;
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

    public List<Skill> getSkillEntities() { return skills; }
    public void setSkillEntities(List<Skill> skills) { this.skills = skills; }

    public String getSkills() {
        return skills == null || skills.isEmpty() ? null
            : skills.stream().map(Skill::getName).collect(java.util.stream.Collectors.joining(", "));
    }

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

    public String getDuplicateOf() { return duplicateOf; }
    public void setDuplicateOf(String duplicateOf) { this.duplicateOf = duplicateOf; }

    public JobType getJobType() { return jobType; }
    public void setJobType(JobType jobType) { this.jobType = jobType; }

    public String getPostedAtLabel() { return postedAtLabel; }
    public void setPostedAtLabel(String postedAtLabel) { this.postedAtLabel = postedAtLabel; }

    public LocalDateTime getArchivedAt() { return archivedAt; }
    public void setArchivedAt(LocalDateTime archivedAt) { this.archivedAt = archivedAt; }

    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }
}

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
    @Index(name = "idx_jp_applied_at", columnList = "applied_at"),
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

    public String getDuplicateOf() { return duplicateOf; }
    public void setDuplicateOf(String duplicateOf) { this.duplicateOf = duplicateOf; }

    public JobType getJobType() { return jobType; }
    public void setJobType(JobType jobType) { this.jobType = jobType; }

    public String getPostedAtLabel() { return postedAtLabel; }
    public void setPostedAtLabel(String postedAtLabel) { this.postedAtLabel = postedAtLabel; }
}

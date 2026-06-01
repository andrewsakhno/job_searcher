package com.jobsearcher.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;

import java.time.LocalDateTime;
import java.time.ZoneId;

@Entity
@Table(name = "job_postings")
public class JobPosting {

    @Column(name = "id", insertable = false, updatable = false)
    private Long id;

    @Id
    private String jobId;
    private String title;
    private String company;
    private String location;

    @Column(length = 1000)
    private String url;

    private String source;
    private String salary;

    @Column(name = "discovered_at")
    private LocalDateTime discoveredAt;

    private boolean notified;

    private String recruiter;

    @Column(length = 2000)
    private String skills;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(columnDefinition = "boolean")
    private Boolean applied;

    @Column(columnDefinition = "boolean")
    private Boolean dismissed;

    @Column(name = "duplicate_of")
    private String duplicateOf;

    public JobPosting() {}

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getJobId() { return jobId; }
    public void setJobId(String jobId) { this.jobId = jobId; }

    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }

    public String getCompany() { return company; }
    public void setCompany(String company) { this.company = company; }

    public String getLocation() { return location; }
    public void setLocation(String location) { this.location = location; }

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

    public String getSkills() { return skills; }
    public void setSkills(String skills) { this.skills = skills; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    public boolean isApplied() { return Boolean.TRUE.equals(applied); }
    public void setApplied(Boolean applied) { this.applied = applied; }

    public boolean isDismissed() { return Boolean.TRUE.equals(dismissed); }
    public void setDismissed(Boolean dismissed) { this.dismissed = dismissed; }

    public String getDuplicateOf() { return duplicateOf; }
    public void setDuplicateOf(String duplicateOf) { this.duplicateOf = duplicateOf; }
}

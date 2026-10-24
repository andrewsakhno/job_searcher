package com.jobsearcher.web.sync;

import java.util.List;

public class VacancyDto {
    private String jobId;
    private String title;
    private String company;
    private List<String> locations;
    private String salary;
    private String source;
    private String subSource;
    private String url;
    private List<String> skills;
    private String discoveredAt;
    private String appliedAt;
    private Boolean dismissed;
    private String recruiter;
    private String lastModifiedAt;
    private String duplicateOf;
    private String postedAtLabel;
    private Integer cvMatchScore;
    private List<String> cvMatchMatches;
    private List<String> cvMatchDifferences;
    private String cvMatchComputedAt;
    private Integer cvMatchVectorScore;
    private List<String> cvMatchVectorMissingSkills;
    private String cvMatchVectorComputedAt;
    private Boolean marked;
    private String markedAt;
    private Boolean recommended;
    private Boolean imported;
    private Long id;

    public VacancyDto() {}

    public String getJobId() { return jobId; }
    public void setJobId(String jobId) { this.jobId = jobId; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getCompany() { return company; }
    public void setCompany(String company) { this.company = company; }
    public List<String> getLocations() { return locations; }
    public void setLocations(List<String> locations) { this.locations = locations; }
    public String getSalary() { return salary; }
    public void setSalary(String salary) { this.salary = salary; }
    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }
    public String getSubSource() { return subSource; }
    public void setSubSource(String subSource) { this.subSource = subSource; }
    public String getUrl() { return url; }
    public void setUrl(String url) { this.url = url; }
    public List<String> getSkills() { return skills; }
    public void setSkills(List<String> skills) { this.skills = skills; }
    public String getDiscoveredAt() { return discoveredAt; }
    public void setDiscoveredAt(String discoveredAt) { this.discoveredAt = discoveredAt; }
    public String getAppliedAt() { return appliedAt; }
    public void setAppliedAt(String appliedAt) { this.appliedAt = appliedAt; }
    public Boolean getDismissed() { return dismissed; }
    public void setDismissed(Boolean dismissed) { this.dismissed = dismissed; }
    public String getRecruiter() { return recruiter; }
    public void setRecruiter(String recruiter) { this.recruiter = recruiter; }
    public String getLastModifiedAt() { return lastModifiedAt; }
    public void setLastModifiedAt(String lastModifiedAt) { this.lastModifiedAt = lastModifiedAt; }
    public String getDuplicateOf() { return duplicateOf; }
    public void setDuplicateOf(String duplicateOf) { this.duplicateOf = duplicateOf; }
    public String getPostedAtLabel() { return postedAtLabel; }
    public void setPostedAtLabel(String postedAtLabel) { this.postedAtLabel = postedAtLabel; }
    public Integer getCvMatchScore() { return cvMatchScore; }
    public void setCvMatchScore(Integer cvMatchScore) { this.cvMatchScore = cvMatchScore; }
    public List<String> getCvMatchMatches() { return cvMatchMatches; }
    public void setCvMatchMatches(List<String> cvMatchMatches) { this.cvMatchMatches = cvMatchMatches; }
    public List<String> getCvMatchDifferences() { return cvMatchDifferences; }
    public void setCvMatchDifferences(List<String> cvMatchDifferences) { this.cvMatchDifferences = cvMatchDifferences; }
    public String getCvMatchComputedAt() { return cvMatchComputedAt; }
    public void setCvMatchComputedAt(String cvMatchComputedAt) { this.cvMatchComputedAt = cvMatchComputedAt; }
    public Integer getCvMatchVectorScore() { return cvMatchVectorScore; }
    public void setCvMatchVectorScore(Integer cvMatchVectorScore) { this.cvMatchVectorScore = cvMatchVectorScore; }
    public List<String> getCvMatchVectorMissingSkills() { return cvMatchVectorMissingSkills; }
    public void setCvMatchVectorMissingSkills(List<String> cvMatchVectorMissingSkills) { this.cvMatchVectorMissingSkills = cvMatchVectorMissingSkills; }
    public String getCvMatchVectorComputedAt() { return cvMatchVectorComputedAt; }
    public void setCvMatchVectorComputedAt(String cvMatchVectorComputedAt) { this.cvMatchVectorComputedAt = cvMatchVectorComputedAt; }
    public Boolean getMarked() { return marked; }
    public void setMarked(Boolean marked) { this.marked = marked; }
    public String getMarkedAt() { return markedAt; }
    public void setMarkedAt(String markedAt) { this.markedAt = markedAt; }
    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Boolean getRecommended() { return recommended; }
    public void setRecommended(Boolean recommended) { this.recommended = recommended; }
    public Boolean getImported() { return imported; }
    public void setImported(Boolean imported) { this.imported = imported; }
}

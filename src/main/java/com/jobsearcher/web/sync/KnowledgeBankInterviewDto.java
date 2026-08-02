package com.jobsearcher.web.sync;

/**
 * One "add a skill gap" submission queued offline from the Android CV-match Differences pills —
 * mirrors the webapp's POST /api/knowledge-bank/interview body (see
 * {@code KnowledgeBankController#interview}).
 */
public class KnowledgeBankInterviewDto {
    private String jobId;
    private String skill;
    private String project;
    private Long projectId;
    private String description;

    public String getJobId() { return jobId; }
    public void setJobId(String jobId) { this.jobId = jobId; }
    public String getSkill() { return skill; }
    public void setSkill(String skill) { this.skill = skill; }
    public String getProject() { return project; }
    public void setProject(String project) { this.project = project; }
    public Long getProjectId() { return projectId; }
    public void setProjectId(Long projectId) { this.projectId = projectId; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
}

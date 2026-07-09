package com.jobsearcher.web.sync;

public class VacancyStatusUpdateDto {
    private String jobId;
    private String appliedAt;
    private Boolean dismissed;
    private String recruiter;

    public String getJobId() { return jobId; }
    public void setJobId(String jobId) { this.jobId = jobId; }
    public String getAppliedAt() { return appliedAt; }
    public void setAppliedAt(String appliedAt) { this.appliedAt = appliedAt; }
    public Boolean getDismissed() { return dismissed; }
    public void setDismissed(Boolean dismissed) { this.dismissed = dismissed; }
    public String getRecruiter() { return recruiter; }
    public void setRecruiter(String recruiter) { this.recruiter = recruiter; }
}

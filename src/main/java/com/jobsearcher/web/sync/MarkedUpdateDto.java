package com.jobsearcher.web.sync;

public class MarkedUpdateDto {
    private String jobId;
    private Boolean marked;
    private String markedAt;

    public String getJobId() { return jobId; }
    public void setJobId(String jobId) { this.jobId = jobId; }
    public Boolean getMarked() { return marked; }
    public void setMarked(Boolean marked) { this.marked = marked; }
    public String getMarkedAt() { return markedAt; }
    public void setMarkedAt(String markedAt) { this.markedAt = markedAt; }
}

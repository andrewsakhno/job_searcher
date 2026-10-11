package com.jobsearcher.web.sync;

/** A rendered CV PDF delivered to Android's file cache; {@code stamp} is the CV's updatedAt (epoch millis). */
public class GeneratedCvDto {
    private String jobId;
    private long stamp;
    private String candidateName;
    private String pdfBase64;

    public GeneratedCvDto(String jobId, long stamp, String candidateName, String pdfBase64) {
        this.jobId = jobId;
        this.stamp = stamp;
        this.candidateName = candidateName;
        this.pdfBase64 = pdfBase64;
    }

    public String getJobId() { return jobId; }
    public long getStamp() { return stamp; }
    public String getCandidateName() { return candidateName; }
    public String getPdfBase64() { return pdfBase64; }
}

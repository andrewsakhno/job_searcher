package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * A vacancy-tailored CV produced by the LLM: the structured content (JSON matching
 * {@link com.jobsearcher.service.CvDocument}) plus the rendered HTML and PDF, materialized right
 * after generation (and re-materialized after a JSON edit) so clients — including the Android app,
 * possibly on a different network — download them without a render step. The JSON stays the source
 * of truth: html/pdf can always be re-rendered from it without another LLM call.
 * One row per vacancy (job_id unique); regeneration overwrites in place.
 */
@Entity
@Table(name = "generated_cvs")
public class GeneratedCv {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "job_id", unique = true, nullable = false)
    private String jobId;

    @Column(name = "language")
    private String language;

    @Column(name = "content_json", columnDefinition = "TEXT")
    private String contentJson;

    @Column(name = "provider")
    private String provider;

    /**
     * {@code "OK"} (a real CV), {@code "ERROR"} (generation failed, {@link #htmlText} holds an error
     * page, no PDF), or {@code "NEEDS_INPUT"} (the LLM could not confidently map a vacancy
     * technology/framework onto a specific master-CV project and asked the candidate to clarify — see
     * {@link #pendingClarifications}); NULL on rows predating this column, treated as {@code "OK"}.
     * A {@code "NEEDS_INPUT"} row keeps {@link #contentJson}/{@link #htmlText}/{@link #pdfBytes} null,
     * same as {@code "ERROR"}, but it is not a failure — it is a deliberate request for candidate
     * input; the pending questions live in {@link #pendingClarifications} until answered.
     */
    @Column(name = "status")
    private String status = "OK";

    /**
     * When {@link #status} is {@code "NEEDS_INPUT"}: a raw JSON-array string of
     * {@code {"topic":"...","question":"..."}} objects the LLM asked the candidate to clarify (stored
     * as a raw JSON string, not a Java collection, mirroring {@link #contentJson}). Null in every other
     * state. Cleared at the start of a fresh generation attempt, then repopulated only if that attempt
     * asks again.
     */
    @Column(name = "pending_clarifications", columnDefinition = "TEXT")
    private String pendingClarifications;

    /**
     * Best-effort ATS-readability warning recorded when the rendered PDF was verified
     * ({@link com.jobsearcher.service.CvRenderService#verifyAts}): {@code null} means the PDF passed
     * (or predates this check / has no PDF, e.g. an ERROR row); a non-null value is a human-readable
     * reason the extracted text looked clipped, name-less, or glyph-corrupted. A warning never blocks
     * generation — the CV/PDF are still stored and served; it's a passive quality signal only.
     */
    @Column(name = "ats_warning", columnDefinition = "TEXT")
    private String atsWarning;

    @Column(name = "html_text", columnDefinition = "TEXT")
    private String htmlText;

    @Column(name = "pdf_bytes")
    private byte[] pdfBytes;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @Column(name = "user_id")
    private String userId = DefaultUser.ID;

    public GeneratedCv() {}

    public GeneratedCv(String jobId, String language, String contentJson, String provider) {
        this.jobId = jobId;
        this.language = language;
        this.contentJson = contentJson;
        this.provider = provider;
        this.createdAt = LocalDateTime.now();
        this.updatedAt = this.createdAt;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getJobId() { return jobId; }
    public void setJobId(String jobId) { this.jobId = jobId; }

    public String getLanguage() { return language; }
    public void setLanguage(String language) { this.language = language; }

    public String getContentJson() { return contentJson; }
    public void setContentJson(String contentJson) { this.contentJson = contentJson; }

    public String getProvider() { return provider; }
    public void setProvider(String provider) { this.provider = provider; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public String getPendingClarifications() { return pendingClarifications; }
    public void setPendingClarifications(String pendingClarifications) { this.pendingClarifications = pendingClarifications; }

    public String getAtsWarning() { return atsWarning; }
    public void setAtsWarning(String atsWarning) { this.atsWarning = atsWarning; }

    public String getHtmlText() { return htmlText; }
    public void setHtmlText(String htmlText) { this.htmlText = htmlText; }

    public byte[] getPdfBytes() { return pdfBytes; }
    public void setPdfBytes(byte[] pdfBytes) { this.pdfBytes = pdfBytes; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }

    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }
}

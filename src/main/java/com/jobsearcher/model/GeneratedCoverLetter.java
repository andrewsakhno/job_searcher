package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * A vacancy-tailored cover letter produced by the LLM: the structured content (JSON matching
 * {@link com.jobsearcher.service.CoverLetterDocument}) plus the rendered HTML and PDF, materialized
 * right after generation (and re-materialized after a JSON edit) so clients download them without a
 * render step. The JSON stays the source of truth: html/pdf can always be re-rendered from it
 * without another LLM call. One row per vacancy (job_id unique); regeneration overwrites in place.
 *
 * <p>Structural mirror of {@link GeneratedCv} — same {@code status} (OK/ERROR) and {@code ats_warning}
 * semantics: an ERROR row has {@code content_json}/{@code pdf_bytes} NULL and {@code html_text}
 * holding a stand-in error page (no PDF is ever produced for a failed generation); a non-null
 * {@code ats_warning} on an OK row is a passive readability warning that never blocks serving.
 */
@Entity
@Table(name = "generated_cover_letters")
public class GeneratedCoverLetter {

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

    /** {@code "OK"} (a real cover letter) or {@code "ERROR"} (generation failed, {@link #htmlText} holds an error page, no PDF); NULL on rows predating this column, treated as {@code "OK"}. */
    @Column(name = "status")
    private String status = "OK";

    /**
     * Best-effort readability warning recorded when the rendered PDF was verified
     * ({@link com.jobsearcher.service.CoverLetterRenderService#verifyReadability}): {@code null}
     * means the PDF passed (or predates this check / has no PDF); a non-null value is a
     * human-readable reason the extracted text looked clipped, name-less, or glyph-corrupted. Never
     * blocks generation — the letter/PDF are still stored and served; a passive quality signal only.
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

    public GeneratedCoverLetter() {}

    public GeneratedCoverLetter(String jobId, String language, String contentJson, String provider) {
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

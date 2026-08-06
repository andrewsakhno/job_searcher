package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * A cached result of the "Generate CV from pasted vacancy text" flow ({@code /vacancies}'
 * cv-generate-manual.js), keyed by a hash of the pasted description + language rather than a jobId
 * (there is no stored {@link JobPosting} to key by). Lets re-opening the modal with the same
 * unmodified text return the previously generated CV instantly instead of re-running the LLM call —
 * see {@link com.jobsearcher.service.CvGenerationService#doGenerateManual}. One row per
 * (description, language) pair; a fresh generation for that same pair overwrites in place. The
 * pasted-text "Clear" button deletes the matching row (see {@link com.jobsearcher.manager.ManualCvGenerationManager#clear}).
 */
@Entity
@Table(name = "manual_cv_generations")
public class ManualCvGeneration {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** SHA-256 hex digest of the pasted description text + language — see {@link com.jobsearcher.manager.ManualCvGenerationManager}. */
    @Column(name = "description_hash", unique = true, nullable = false)
    private String descriptionHash;

    @Column(name = "language")
    private String language;

    @Column(name = "content_json", columnDefinition = "TEXT")
    private String contentJson;

    @Column(name = "html_text", columnDefinition = "TEXT")
    private String htmlText;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "user_id")
    private String userId = DefaultUser.ID;

    public ManualCvGeneration() {}

    public ManualCvGeneration(String descriptionHash, String language, String contentJson, String htmlText) {
        this.descriptionHash = descriptionHash;
        this.language = language;
        this.contentJson = contentJson;
        this.htmlText = htmlText;
        this.createdAt = LocalDateTime.now();
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getDescriptionHash() { return descriptionHash; }
    public void setDescriptionHash(String descriptionHash) { this.descriptionHash = descriptionHash; }

    public String getLanguage() { return language; }
    public void setLanguage(String language) { this.language = language; }

    public String getContentJson() { return contentJson; }
    public void setContentJson(String contentJson) { this.contentJson = contentJson; }

    public String getHtmlText() { return htmlText; }
    public void setHtmlText(String htmlText) { this.htmlText = htmlText; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }
}

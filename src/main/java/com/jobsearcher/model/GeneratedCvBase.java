package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.LocalDateTime;

/**
 * A cached, vacancy-neutral {@link com.jobsearcher.service.CvDocument} — the "base" half of the
 * base+patch CV-generation split (see {@link com.jobsearcher.service.CvGenerationService}). Built
 * once per {@code (stateHash, language, provider)} by converting the Master CV + confirmed
 * Knowledge Bank into the canonical CV JSON schema (placeholders stripped, {@code &skill} markers
 * resolved, {@code **skill**} markers always kept), then reused across every vacancy for that
 * candidate state instead of re-sending the full Master CV/Knowledge Bank to the LLM on every
 * generation. {@code stateHash} is a SHA-256 of the Master CV text + confirmed Knowledge Bank block
 * + the active base prompt, so editing any of those invalidates every cached row for free — see
 * {@link com.jobsearcher.manager.GeneratedCvBaseManager#buildStateHash}.
 */
@Entity
@Table(name = "generated_cv_base",
        uniqueConstraints = @UniqueConstraint(columnNames = {"state_hash", "language", "provider"}))
public class GeneratedCvBase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "state_hash", nullable = false)
    private String stateHash;

    @Column(name = "language")
    private String language;

    @Column(name = "provider")
    private String provider;

    @Column(name = "content_json", columnDefinition = "TEXT")
    private String contentJson;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "user_id")
    private String userId = DefaultUser.ID;

    public GeneratedCvBase() {}

    public GeneratedCvBase(String stateHash, String language, String provider, String contentJson) {
        this.stateHash = stateHash;
        this.language = language;
        this.provider = provider;
        this.contentJson = contentJson;
        this.createdAt = LocalDateTime.now();
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getStateHash() { return stateHash; }
    public void setStateHash(String stateHash) { this.stateHash = stateHash; }

    public String getLanguage() { return language; }
    public void setLanguage(String language) { this.language = language; }

    public String getProvider() { return provider; }
    public void setProvider(String provider) { this.provider = provider; }

    public String getContentJson() { return contentJson; }
    public void setContentJson(String contentJson) { this.contentJson = contentJson; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }
}

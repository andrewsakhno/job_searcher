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
 * One manually-entered {@code key: value} fact about a {@link LinkedinManagedContact} — e.g. "cv_requested:
 * yes" or "job_description: ...". Candidate-curated (set from the Profile page's LinkedIn Agent "Recent
 * activity" chat pane, via a tag toggle on each of the persona's own message bubbles — see {@code
 * ExtensionApiController#saveClassification}), unlike everything else on this
 * thread which is written by the extension/LLM pipeline. Intended as a small hand-built RAG/context store
 * for the LinkedIn chat-reply drafting flow, replacing the disabled automatic per-message classifier
 * ({@link com.jobsearcher.service.LinkedinCvIntentClassifierService#ENABLED}) — still an early/raw idea.
 */
@Entity
@Table(name = "linkedin_contact_classifications", uniqueConstraints = @UniqueConstraint(columnNames = {"thread_id", "classification_key"}))
public class LinkedinContactClassification {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "thread_id", nullable = false)
    private String threadId;

    @Column(name = "classification_key", nullable = false)
    private String key;

    @Column(name = "classification_value", columnDefinition = "TEXT")
    private String value;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    protected LinkedinContactClassification() {}

    public LinkedinContactClassification(String threadId, String key, String value) {
        this.threadId = threadId;
        this.key = key;
        this.value = value;
        this.createdAt = LocalDateTime.now();
    }

    public Long getId() { return id; }

    public String getThreadId() { return threadId; }

    public String getKey() { return key; }

    public String getValue() { return value; }
    public void setValue(String value) { this.value = value; }

    public LocalDateTime getCreatedAt() { return createdAt; }
}

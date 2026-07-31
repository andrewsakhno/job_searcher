package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * One (bad answer &rarr; ideal answer) pair for a future LoRA fine-tune of the small local model.
 * Captured from a vacancy whose CV-match score the active local model (e.g. {@code gemma2:2b})
 * answered poorly: {@link #prompt} and {@link #badResponseRaw} are copied verbatim off the job's
 * {@code cv_match_last_*} columns, then the same prompt is re-sent to Gemini and its answer stored as
 * {@link #idealResponseRaw} — the "completion" side of the training pair.
 *
 * <p>Lifecycle is the {@link #status} string: {@code CAPTURED} (bad answer recorded, no ideal answer
 * yet) &rarr; {@code LABELED} (Gemini answered; {@link #labeledAt} set) &rarr; {@code EXPORTED}
 * (written into a JSONL dataset and handed to the training script). Only {@code LABELED} rows are
 * exportable — a row with no ideal answer has no completion to train against.
 *
 * <p>The link to the vacancy is a plain {@code jobId} String column (FK-by-convention to
 * {@link JobPosting#getJobId()}), <em>not</em> a JPA relation — mirroring
 * {@link KnowledgeBankEntry#getJobId()}/{@link GeneratedCv#getJobId()}.
 */
@Entity
@Table(name = "llm_training_examples")
public class LlmTrainingExample {

    /** Bad answer recorded; no ideal answer requested yet. */
    public static final String STATUS_CAPTURED = "CAPTURED";
    /** Gemini has supplied the ideal answer — the row is a complete training pair, ready to export. */
    public static final String STATUS_LABELED = "LABELED";
    /** Already written into a JSONL dataset that the training script consumed successfully. */
    public static final String STATUS_EXPORTED = "EXPORTED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** FK-by-convention to {@link JobPosting#getJobId()} — the vacancy whose scoring produced the bad answer (plain String column, not a JPA relation). */
    @Column(name = "job_id", nullable = false)
    private String jobId;

    /** The exact prompt both answers respond to — copied off {@code job_postings.cv_match_last_prompt}, never rebuilt (a rebuild would drift if the template/CV changed since). */
    @Column(name = "prompt", columnDefinition = "TEXT")
    private String prompt;

    /** {@code LlmProvider} name of the engine that produced the bad answer (typically {@code OLLAMA}). */
    @Column(name = "bad_provider")
    private String badProvider;

    /** The model that produced the bad answer — also the {@code --base-model} the training script is invoked with on export. */
    @Column(name = "bad_model")
    private String badModel;

    @Column(name = "bad_response_raw", columnDefinition = "TEXT")
    private String badResponseRaw;

    /** Provider of the ideal answer (typically {@code GEMINI}); null until labeled. */
    @Column(name = "ideal_provider")
    private String idealProvider;

    /** Model that produced the ideal answer; null until labeled. */
    @Column(name = "ideal_model")
    private String idealModel;

    /** The ideal answer's raw text — the "completion" side of the training pair; null until labeled. */
    @Column(name = "ideal_response_raw", columnDefinition = "TEXT")
    private String idealResponseRaw;

    /** {@link #STATUS_CAPTURED}/{@link #STATUS_LABELED}/{@link #STATUS_EXPORTED}. */
    @Column(name = "status")
    private String status;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    /** When the ideal answer landed; null while {@link #STATUS_CAPTURED}. */
    @Column(name = "labeled_at")
    private LocalDateTime labeledAt;

    @Column(name = "user_id")
    private String userId = DefaultUser.ID;

    public LlmTrainingExample() {}

    public LlmTrainingExample(String jobId, String prompt, String badProvider, String badModel,
                              String badResponseRaw, String status, LocalDateTime createdAt) {
        this.jobId = jobId;
        this.prompt = prompt;
        this.badProvider = badProvider;
        this.badModel = badModel;
        this.badResponseRaw = badResponseRaw;
        this.status = status;
        this.createdAt = createdAt;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getJobId() { return jobId; }
    public void setJobId(String jobId) { this.jobId = jobId; }

    public String getPrompt() { return prompt; }
    public void setPrompt(String prompt) { this.prompt = prompt; }

    public String getBadProvider() { return badProvider; }
    public void setBadProvider(String badProvider) { this.badProvider = badProvider; }

    public String getBadModel() { return badModel; }
    public void setBadModel(String badModel) { this.badModel = badModel; }

    public String getBadResponseRaw() { return badResponseRaw; }
    public void setBadResponseRaw(String badResponseRaw) { this.badResponseRaw = badResponseRaw; }

    public String getIdealProvider() { return idealProvider; }
    public void setIdealProvider(String idealProvider) { this.idealProvider = idealProvider; }

    public String getIdealModel() { return idealModel; }
    public void setIdealModel(String idealModel) { this.idealModel = idealModel; }

    public String getIdealResponseRaw() { return idealResponseRaw; }
    public void setIdealResponseRaw(String idealResponseRaw) { this.idealResponseRaw = idealResponseRaw; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public LocalDateTime getLabeledAt() { return labeledAt; }
    public void setLabeledAt(LocalDateTime labeledAt) { this.labeledAt = labeledAt; }

    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }
}

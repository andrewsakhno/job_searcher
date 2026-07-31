package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * A single {@code (project, skill) -> description} fact in the candidate's knowledge bank: how a
 * given skill/technology was actually used on a given project from the master CV. This is the
 * reusable memory injected into every CV generation prompt so the model never fabricates or re-asks
 * about something already known.
 *
 * <p>Populated by three entry points, all of which now feed the same {@link #status} {@code DRAFT} →
 * AI-assistant dialogue → {@code CONFIRMED} lifecycle:
 * <ul>
 *   <li>the CV-generation clarification chat ({@link #source} {@code DIALOGUE}) — the LLM asked
 *       {@link #question} because it couldn't confidently map a vacancy skill onto a master CV project,
 *       and the candidate's answer became {@link #description} (see
 *       {@code CvGenerationService#answerClarifications}). This path writes two rows per answer: an
 *       immediately-{@code CONFIRMED} one (so the answer is usable by the CV regeneration that runs
 *       right after) plus a {@code DRAFT} one queued for later deepening;</li>
 *   <li>the {@code /profile} Knowledge Bank card ({@link #source} {@code MANUAL}) — typed by hand, with
 *       no {@link #jobId} and hence no {@link #vacancyText}, {@link #question} filled from the fixed
 *       {@code KnowledgeBankManager.INTERVIEW_QUESTION_TEMPLATE}. Upserted by (project, skill) so
 *       re-editing the same pair overwrites in place, but always left {@code DRAFT};</li>
 *   <li>the CV-match "interview me about this skill" widget ({@link #source} {@code DIALOGUE}), where no
 *       LLM is involved in the capture itself — the skill is one of the vacancy's extracted
 *       {@code requiredSkills} and {@link #question} is that same fixed template.</li>
 * </ul>
 *
 * <p>{@link #project} is a free-text label (e.g. matching a "WORK EXPERIENCE" block in the master
 * CV), not a hard foreign key — the master CV itself stays plain text.
 *
 * <p>{@link #jobId} is a plain {@code String} column (FK-by-convention to
 * {@link JobPosting#getJobId()}), mirroring how {@link GeneratedCv#getJobId()} and
 * {@link JobApplicationEmailMatch#getJobId()} reference a vacancy in this codebase.
 *
 * <p>Every {@code DRAFT} row, whatever created it, is walked by the same
 * {@code KnowledgeBankDialogueService} multi-turn LLM dialogue (grounded in {@link #vacancyText} when
 * there is one); only once the candidate explicitly confirms the dialogue's proposed summary does the
 * row become {@link #status} {@code CONFIRMED} with {@link #aiAssistantResult} populated.
 * Re-interviewing an already-confirmed (project, skill, jobId) always inserts a new draft row rather
 * than overwriting — multiple confirmed results can legitimately accumulate per (project, skill) over
 * time, one per vacancy/dialogue session.
 */
@Entity
@Table(name = "knowledge_bank_entries")
public class KnowledgeBankEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Free-text project/role label, e.g. "NBTY — Senior Backend Engineer 2019-2021". */
    @Column(name = "project", nullable = false)
    private String project;

    /** The technology/skill this entry describes usage of. */
    @Column(name = "skill", nullable = false)
    private String skill;

    /** How the candidate used {@link #skill} on {@link #project} — the reusable fact itself. */
    @Column(name = "description", columnDefinition = "TEXT", nullable = false)
    private String description;

    /**
     * The question that prompted this answer — either written by the LLM (CV-generation clarification
     * flow) or filled from the fixed {@code KnowledgeBankManager.INTERVIEW_QUESTION_TEMPLATE} (both the
     * CV-match interview widget and the {@code /profile} MANUAL form, neither of which involves an LLM
     * at capture time). Only legacy MANUAL rows predating the unified draft lifecycle have it null.
     */
    @Column(name = "question", columnDefinition = "TEXT")
    private String question;

    /** {@code MANUAL} (typed on {@code /profile}) or {@code DIALOGUE} (answered during CV generation). */
    @Column(name = "source", nullable = false)
    private String source;

    /** FK-by-convention to {@link JobPosting#getJobId()} — the vacancy whose generation raised this; null for {@code MANUAL} entries. */
    @Column(name = "job_id")
    private String jobId;

    /**
     * FK-by-convention to {@code CandidateProject.id} — best-effort informational only, exactly like
     * {@link #jobId}: {@code CandidateProjectManager#replaceAll} wholesale-replaces every row (fresh
     * IDENTITY ids) on each master-CV re-parse, so a stale id here is expected and must never be
     * joined against for correctness. {@link #project} stays the authoritative label.
     */
    @Column(name = "project_id")
    private Long projectId;

    /**
     * Snapshot of {@code JobPosting#getDescription()} at the time this entry was created — kept
     * because {@link #jobId} alone doesn't survive the posting being edited or deleted later, and the
     * dialogue ({@code KnowledgeBankDialogueService}) needs the vacancy text to ground its questions
     * on every turn (the LLM engine is stateless per call, so this is re-sent each turn, not read live).
     */
    @Column(name = "vacancy_text", columnDefinition = "TEXT")
    private String vacancyText;

    /**
     * The AI assistant's finalized result — the LLM's synthesis once a
     * {@code KnowledgeBankDialogueService} dialogue concludes and the candidate explicitly confirms it,
     * distinct from the candidate's original free-text {@link #description} ("preliminary diagnosis").
     * Null until confirmed, regardless of which entry point created the draft. When present,
     * {@code CvGenerationService#knowledgeBankBlock()} prefers this over {@link #description}.
     */
    @Column(name = "ai_assistant_result", columnDefinition = "TEXT")
    private String aiAssistantResult;

    /**
     * Accumulating {@code [{"role":"bot"|"user","text":...,"skipped":bool}]} JSON array for an
     * in-progress dialogue — needed because {@link com.jobsearcher.service.llm.LLMAbstractEngine} calls
     * are stateless per turn, so each turn resends the full transcript built from this column. Same
     * raw-JSON-blob-in-a-TEXT-column shape as {@code GeneratedCv#getPendingClarifications()}.
     */
    @Column(name = "dialogue_transcript", columnDefinition = "TEXT")
    private String dialogueTranscript;

    /**
     * {@code null} or {@code "CONFIRMED"} = a finalized fact (same null-safe convention as
     * {@code GeneratedCvManager#isOk}, so pre-existing rows before this column existed stay confirmed);
     * {@code "DRAFT"} = created by any of the three entry points (see class javadoc) and awaiting a
     * {@code KnowledgeBankDialogueService} dialogue — excluded from
     * {@code CvGenerationService#knowledgeBankBlock()} until confirmed.
     */
    @Column(name = "status")
    private String status;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @Column(name = "user_id")
    private String userId = DefaultUser.ID;

    public KnowledgeBankEntry() {}

    public KnowledgeBankEntry(String project, String skill, String description, String question,
                               String source, String jobId, LocalDateTime createdAt, LocalDateTime updatedAt) {
        this.project = project;
        this.skill = skill;
        this.description = description;
        this.question = question;
        this.source = source;
        this.jobId = jobId;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getProject() { return project; }
    public void setProject(String project) { this.project = project; }

    public String getSkill() { return skill; }
    public void setSkill(String skill) { this.skill = skill; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    public String getQuestion() { return question; }
    public void setQuestion(String question) { this.question = question; }

    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }

    public String getJobId() { return jobId; }
    public void setJobId(String jobId) { this.jobId = jobId; }

    public Long getProjectId() { return projectId; }
    public void setProjectId(Long projectId) { this.projectId = projectId; }

    public String getVacancyText() { return vacancyText; }
    public void setVacancyText(String vacancyText) { this.vacancyText = vacancyText; }

    public String getAiAssistantResult() { return aiAssistantResult; }
    public void setAiAssistantResult(String aiAssistantResult) { this.aiAssistantResult = aiAssistantResult; }

    public String getDialogueTranscript() { return dialogueTranscript; }
    public void setDialogueTranscript(String dialogueTranscript) { this.dialogueTranscript = dialogueTranscript; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }

    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }
}

package com.jobsearcher.web.sync;

/** One knowledge-bank row (DRAFT/IN_PROGRESS/GAP/LEARNT queue) for Android's AI Assistant tab — same fields the dialogue engine needs to build its prompt (see {@code KnowledgeBankDialogueService#buildPrompt}), so the phone can run the dialogue entirely offline against Gemini once synced. */
public class KnowledgeBankEntryDto {
    private Long id;
    private String project;
    private String skill;
    private String description;
    private String jobId;
    private String vacancyText;
    private String dialogueTranscript;
    /** {@code DRAFT}/{@code IN_PROGRESS}/{@code GAP}/{@code LEARNT} — lets Android tell a not-yet-started skill gap (GAP, offers a training hand-off) apart from one ready for the reinforcement quiz (LEARNT), instead of coalescing everything to DRAFT. */
    private String status;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getProject() { return project; }
    public void setProject(String project) { this.project = project; }
    public String getSkill() { return skill; }
    public void setSkill(String skill) { this.skill = skill; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getJobId() { return jobId; }
    public void setJobId(String jobId) { this.jobId = jobId; }
    public String getVacancyText() { return vacancyText; }
    public void setVacancyText(String vacancyText) { this.vacancyText = vacancyText; }
    public String getDialogueTranscript() { return dialogueTranscript; }
    public void setDialogueTranscript(String dialogueTranscript) { this.dialogueTranscript = dialogueTranscript; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
}

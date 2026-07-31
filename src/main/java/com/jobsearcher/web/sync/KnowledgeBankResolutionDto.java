package com.jobsearcher.web.sync;

/** Android's terminal outcome of a locally-run AI Assistant dialogue for one draft entry — mirrors the two synchronous actions {@code KnowledgeBankDialogueController#confirm}/{@code #skip}. {@code aiAssistantResult} is null for a skip. {@code dialogueTranscript} is carried back so the webapp's copy reflects the phone-run conversation. */
public class KnowledgeBankResolutionDto {
    private Long entryId;
    /** {@code CONFIRMED} or {@code SKIPPED}. */
    private String status;
    private String aiAssistantResult;
    private String dialogueTranscript;

    public Long getEntryId() { return entryId; }
    public void setEntryId(Long entryId) { this.entryId = entryId; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getAiAssistantResult() { return aiAssistantResult; }
    public void setAiAssistantResult(String aiAssistantResult) { this.aiAssistantResult = aiAssistantResult; }
    public String getDialogueTranscript() { return dialogueTranscript; }
    public void setDialogueTranscript(String dialogueTranscript) { this.dialogueTranscript = dialogueTranscript; }
}

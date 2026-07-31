package com.jobsearcher.web.sync;

import java.util.List;

public class SyncResponse {
    private String syncedAt;
    private List<VacancyDto> vacancies;
    private List<String> removedJobIds;
    private List<FilterEntryDto> filterEntries;
    private List<NoteDto> notes;
    private int cvMatchThresholdGreen;
    private int cvMatchThresholdYellowLow;
    private int cvMatchThresholdYellowHigh;
    /**
     * jobIds of every vacancy that currently has a generated CV — full current state on every
     * sync (like {@code filterEntries}), not a delta: generating/deleting a CV does not touch the
     * vacancy row's {@code lastModifiedAt}, so a delta keyed on it would miss the change.
     */
    private List<String> generatedCvJobIds;
    /**
     * Full current state (not a delta): every jobId that exists in {@code job_postings} right now.
     * Android diffs this against its local mirror and deletes anything not present, so ANY deletion
     * path on the webapp (compact, retention cleanup, etc.) is reconciled — webapp is the single
     * source of truth. Complements the faster explicit {@code removedJobIds} delta signal.
     */
    private List<String> activeJobIds;
    /**
     * Full current state (not a delta): every row currently in {@code job_application_email_matches}.
     * Sent complete on every sync because match volume is small (matches only ever attach to applied
     * vacancies) and there's no cheap timestamp cursor for it yet — Android replaces its mirror wholesale.
     */
    private List<EmailMatchDto> emailMatches;
    /** Current Gemini API key from {@code /llm-config} — lets the Android AI Assistant tab call Gemini directly, independent of the webapp being reachable. Blank if unconfigured. */
    private String geminiApiKey;
    /** The configured Gemini model cascade (stripped {@code models/} prefix, heaviest first) — same list {@link #geminiApiKey} is paired with on {@code /llm-config}. */
    private List<String> geminiModels;
    /** Current effective Knowledge Bank dialogue prompt (saved override or {@code default-values.yml} fallback) — needed to build the same prompt on-device. */
    private String kbDialoguePrompt;
    /** Draft knowledge-bank entries awaiting an AI Assistant dialogue — full current queue (not a delta), mirrored into Android's Room so the dialogue can run fully offline. */
    private List<KnowledgeBankEntryDto> knowledgeBankDrafts;

    public SyncResponse(String syncedAt, List<VacancyDto> vacancies, List<String> removedJobIds,
                        List<FilterEntryDto> filterEntries, List<NoteDto> notes,
                        int cvMatchThresholdGreen, int cvMatchThresholdYellowLow, int cvMatchThresholdYellowHigh,
                        List<String> generatedCvJobIds, List<String> activeJobIds,
                        List<EmailMatchDto> emailMatches, String geminiApiKey, List<String> geminiModels,
                        String kbDialoguePrompt, List<KnowledgeBankEntryDto> knowledgeBankDrafts) {
        this.syncedAt = syncedAt;
        this.vacancies = vacancies;
        this.removedJobIds = removedJobIds;
        this.filterEntries = filterEntries;
        this.notes = notes;
        this.cvMatchThresholdGreen = cvMatchThresholdGreen;
        this.cvMatchThresholdYellowLow = cvMatchThresholdYellowLow;
        this.cvMatchThresholdYellowHigh = cvMatchThresholdYellowHigh;
        this.generatedCvJobIds = generatedCvJobIds;
        this.activeJobIds = activeJobIds;
        this.emailMatches = emailMatches;
        this.geminiApiKey = geminiApiKey;
        this.geminiModels = geminiModels;
        this.kbDialoguePrompt = kbDialoguePrompt;
        this.knowledgeBankDrafts = knowledgeBankDrafts;
    }

    public String getSyncedAt() { return syncedAt; }
    public List<VacancyDto> getVacancies() { return vacancies; }
    public List<String> getRemovedJobIds() { return removedJobIds; }
    public List<FilterEntryDto> getFilterEntries() { return filterEntries; }
    public List<NoteDto> getNotes() { return notes; }
    public int getCvMatchThresholdGreen() { return cvMatchThresholdGreen; }
    public int getCvMatchThresholdYellowLow() { return cvMatchThresholdYellowLow; }
    public int getCvMatchThresholdYellowHigh() { return cvMatchThresholdYellowHigh; }
    public List<String> getGeneratedCvJobIds() { return generatedCvJobIds; }
    public List<String> getActiveJobIds() { return activeJobIds; }
    public List<EmailMatchDto> getEmailMatches() { return emailMatches; }
    public String getGeminiApiKey() { return geminiApiKey; }
    public List<String> getGeminiModels() { return geminiModels; }
    public String getKbDialoguePrompt() { return kbDialoguePrompt; }
    public List<KnowledgeBankEntryDto> getKnowledgeBankDrafts() { return knowledgeBankDrafts; }
}

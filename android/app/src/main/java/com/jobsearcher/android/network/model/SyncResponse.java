package com.jobsearcher.android.network.model;

import com.google.gson.annotations.SerializedName;
import java.util.List;

public class SyncResponse {
    @SerializedName("syncedAt")      public String syncedAt;
    @SerializedName("vacancies")     public List<VacancyDto> vacancies;
    @SerializedName("removedJobIds") public List<String> removedJobIds;
    @SerializedName("filterEntries") public List<FilterEntryDto> filterEntries;
    @SerializedName("notes")         public List<NoteDto> notes;
    @SerializedName("cvMatchThresholdGreen")     public int cvMatchThresholdGreen;
    @SerializedName("cvMatchThresholdYellowLow") public int cvMatchThresholdYellowLow;
    @SerializedName("cvMatchThresholdYellowHigh") public int cvMatchThresholdYellowHigh;
    /** Full current state (not a delta) of vacancies that have a generated CV on the webapp. */
    @SerializedName("generatedCvJobIds") public List<String> generatedCvJobIds;
    /** Complete current snapshot (not a delta) of every job_id the webapp still has — used to
     *  reconcile local rows the webapp no longer has (full-reconciliation safety net). */
    @SerializedName("activeJobIds") public List<String> activeJobIds;
    /** Full current state (not a delta) of every Gmail-reply match for applied vacancies,
     *  from the webapp's job_application_email_matches table. */
    @SerializedName("emailMatches") public List<EmailMatchDto> emailMatches;
    /** Current Gemini API key from {@code /llm-config} — lets the AI Assistant tab call Gemini directly, without the webapp being reachable. */
    @SerializedName("geminiApiKey") public String geminiApiKey;
    /** Configured Gemini model cascade (stripped {@code models/} prefix, heaviest first). */
    @SerializedName("geminiModels") public List<String> geminiModels;
    /** Current effective Knowledge Bank dialogue prompt. */
    @SerializedName("kbDialoguePrompt") public String kbDialoguePrompt;
    /** Full current DRAFT queue (not a delta) for the AI Assistant tab. */
    @SerializedName("knowledgeBankDrafts") public List<KnowledgeBankEntryDto> knowledgeBankDrafts;
}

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
    /** Current Gemini paid-tier API key from {@code /llm-config} — lets the AI Assistant tab call Gemini directly, without the webapp being reachable. */
    @SerializedName("geminiApiKey") public String geminiApiKey;
    /** Configured paid-tier Gemini model cascade (stripped {@code models/} prefix, heaviest first). */
    @SerializedName("geminiModels") public List<String> geminiModels;
    /** Current Gemini free-tier API key (own key, separate from {@link #geminiApiKey}) — see the webapp's {@code LLMGeminiEngine} free/paid tier design. */
    @SerializedName("geminiFreeApiKey") public String geminiFreeApiKey;
    /** Configured free-tier Gemini model cascade — tried first, falling through to {@link #geminiModels}/{@link #geminiApiKey} once exhausted. */
    @SerializedName("geminiFreeModels") public List<String> geminiFreeModels;
    /** Current effective Knowledge Bank dialogue prompt. */
    @SerializedName("kbDialoguePrompt") public String kbDialoguePrompt;
    /** Current effective Knowledge Bank reinforcement-quiz prompt — used only for LEARNT entries. */
    @SerializedName("kbQuizPrompt") public String kbQuizPrompt;
    /** Full current DRAFT/IN_PROGRESS/GAP/LEARNT queue (not a delta) for the AI Assistant tab. */
    @SerializedName("knowledgeBankDrafts") public List<KnowledgeBankEntryDto> knowledgeBankDrafts;
    /**
     * Full current state (not a delta) of every non-dismissed LinkedIn ready draft ever created,
     * newest first — backs the single merged LinkedIn Notifications tab (still-pending rows get
     * Send/edit controls, actioned/sent rows render read-only).
     */
    @SerializedName("linkedinNotifications") public List<LinkedinReadyDraftDto> linkedinNotifications;
    /** Full current snapshot (not a delta) of recent Facebook group posts, newest first — backs the bottom-nav "FB Groups" tab. */
    @SerializedName("facebookPosts") public List<FacebookPostDto> facebookPosts;
    /** CV PDFs missing/stale in the file cache (capped per sync; the rest arrive on later syncs). */
    @SerializedName("generatedCvs") public List<GeneratedCvDto> generatedCvs;
}

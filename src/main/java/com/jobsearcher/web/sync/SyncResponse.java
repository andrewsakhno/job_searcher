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
    /** Current Gemini (paid-tier) API key from {@code /llm-config} — lets the Android AI Assistant tab call Gemini directly, independent of the webapp being reachable. Blank if unconfigured. */
    private String geminiApiKey;
    /** The configured paid-tier Gemini model cascade (stripped {@code models/} prefix, heaviest first) — same list {@link #geminiApiKey} is paired with on {@code /llm-config}. */
    private List<String> geminiModels;
    /** Current Gemini free-tier API key (own key, separate from {@link #geminiApiKey}) — see {@code LLMGeminiEngine}'s free/paid tier Javadoc. Blank if unconfigured. */
    private String geminiFreeApiKey;
    /** The configured free-tier Gemini model cascade (stripped {@code models/} prefix, heaviest first) — same list {@link #geminiFreeApiKey} is paired with on {@code /llm-config}'s "Бесплатный ключ" sub-tab. Android should try this cascade first, falling through to {@link #geminiModels}/{@link #geminiApiKey} once exhausted, mirroring the webapp's {@code LLMGeminiEngine#configuredModels()}. */
    private List<String> geminiFreeModels;
    /** Current effective Knowledge Bank dialogue prompt (saved override or {@code default-values.yml} fallback) — needed to build the same prompt on-device. */
    private String kbDialoguePrompt;
    /** Current effective Knowledge Bank reinforcement-quiz prompt — same saved-override/default fallback as {@link #kbDialoguePrompt}, used only for {@code LEARNT} entries in {@link #knowledgeBankDrafts}. */
    private String kbQuizPrompt;
    /** Draft/in-progress/gap/learnt knowledge-bank entries for the AI Assistant tab — full current queue (not a delta), mirrored into Android's Room so the dialogue (or, for LEARNT, the quiz) can run fully offline. */
    private List<KnowledgeBankEntryDto> knowledgeBankDrafts;
    /**
     * Full current state (not a delta) of every non-dismissed LinkedIn ready draft ever created,
     * newest first, {@code approvedForSend}/{@code sent}/{@code sentAt} included — backs the Android
     * app's single merged LinkedIn Notifications tab (still-pending rows render with Send/edit
     * controls, actioned/sent rows render read-only) and its "Send" action ({@code PATCH
     * .../ready-drafts/{id}/approve-send}) even when it arrived via a normal sync rather than the
     * FCM push that usually triggers it.
     */
    private List<LinkedinReadyDraftDto> linkedinNotifications;
    /**
     * Recent Facebook group posts (see {@code FacebookPostManager#findRecent}, same recency window
     * as {@code SyncService#buildFacebookPosts}), newest first — full current snapshot of that
     * window on every sync, not a delta, mirroring {@link #emailMatches}: read-only, no per-item
     * state to preserve, so Android just replaces its local mirror wholesale.
     */
    private List<FacebookPostDto> facebookPosts;
    /** CV PDFs missing/stale in the client's file cache (capped per sync; the rest follow on later syncs). */
    private List<GeneratedCvDto> generatedCvs;

    public List<GeneratedCvDto> getGeneratedCvs() { return generatedCvs; }
    public void setGeneratedCvs(List<GeneratedCvDto> generatedCvs) { this.generatedCvs = generatedCvs; }

    public SyncResponse(String syncedAt, List<VacancyDto> vacancies, List<String> removedJobIds,
                        List<FilterEntryDto> filterEntries, List<NoteDto> notes,
                        int cvMatchThresholdGreen, int cvMatchThresholdYellowLow, int cvMatchThresholdYellowHigh,
                        List<String> generatedCvJobIds, List<String> activeJobIds,
                        List<EmailMatchDto> emailMatches, String geminiApiKey, List<String> geminiModels,
                        String geminiFreeApiKey, List<String> geminiFreeModels,
                        String kbDialoguePrompt, String kbQuizPrompt, List<KnowledgeBankEntryDto> knowledgeBankDrafts,
                        List<LinkedinReadyDraftDto> linkedinNotifications, List<FacebookPostDto> facebookPosts) {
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
        this.geminiFreeApiKey = geminiFreeApiKey;
        this.geminiFreeModels = geminiFreeModels;
        this.kbDialoguePrompt = kbDialoguePrompt;
        this.kbQuizPrompt = kbQuizPrompt;
        this.knowledgeBankDrafts = knowledgeBankDrafts;
        this.linkedinNotifications = linkedinNotifications;
        this.facebookPosts = facebookPosts;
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
    public String getGeminiFreeApiKey() { return geminiFreeApiKey; }
    public List<String> getGeminiFreeModels() { return geminiFreeModels; }
    public String getKbDialoguePrompt() { return kbDialoguePrompt; }
    public String getKbQuizPrompt() { return kbQuizPrompt; }
    public List<KnowledgeBankEntryDto> getKnowledgeBankDrafts() { return knowledgeBankDrafts; }
    public List<LinkedinReadyDraftDto> getLinkedinNotifications() { return linkedinNotifications; }
    public List<FacebookPostDto> getFacebookPosts() { return facebookPosts; }
}

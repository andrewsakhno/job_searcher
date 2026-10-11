package com.jobsearcher.web.sync;

import java.util.ArrayList;
import java.util.List;

public class SyncRequest {
    private String lastSyncAt;
    /**
     * Set by clients that move vacancies and Facebook posts through {@code POST /api/sync/exchange}
     * (outbox/inbox): the server then leaves those entities out of this legacy response entirely.
     */
    private boolean outboxMode;
    private List<VacancyStatusUpdateDto> vacancyStatusUpdates = new ArrayList<>();
    private List<FilterEntryDto> filterAdds = new ArrayList<>();
    private List<FilterEntryDto> filterRemoves = new ArrayList<>();
    private List<NoteDto> noteUpserts = new ArrayList<>();
    private List<Long> noteDeletes = new ArrayList<>();
    private List<MarkedUpdateDto> markedUpdates = new ArrayList<>();
    private List<String> acknowledgedVacancyJobIds = new ArrayList<>();
    /** jobIds whose "recommended" flag was cleared on Android — monotonic (clear-only; only the MCP tool can set it). */
    private List<String> recommendedClears = new ArrayList<>();
    /** Terminal outcomes of AI Assistant dialogues run locally on Android since the last sync. */
    private List<KnowledgeBankResolutionDto> knowledgeBankResolutions = new ArrayList<>();
    /** New "skill gap" captures queued offline from the CV-match Differences pills since the last sync. */
    private List<KnowledgeBankInterviewDto> knowledgeBankInterviews = new ArrayList<>();
    /** Ids of LinkedIn notification-history rows swiped away on Android — same monotonic "flag pushed up, never cleared" idiom as {@link #vacancyStatusUpdates}' dismissed. */
    private List<Long> linkedinNotificationDismissals = new ArrayList<>();
    /** Ids of Facebook posts swiped away on Android's FB Groups tab — same monotonic "flag pushed up, never cleared" idiom as {@link #linkedinNotificationDismissals}. */
    private List<Long> facebookPostDeletions = new ArrayList<>();
    /** Ids of Facebook posts hidden via Android's FB Groups pill "Скрыть" button — same monotonic idiom as {@link #facebookPostDeletions}. */
    private List<Long> facebookPostHidden = new ArrayList<>();
    /** Ids of Facebook posts flagged via Android's FB Groups pill "Полезно" button — same monotonic idiom as {@link #facebookPostDeletions}. */
    private List<Long> facebookPostUseful = new ArrayList<>();
    /** How many days back to fetch, from the FB Groups tab's local "days" filter — null falls back to {@code SyncService#DEFAULT_FACEBOOK_POSTS_SYNC_DAYS}. */
    private Integer facebookPostsDays;
    /** Days after which a vacancy's "recommended" flag auto-clears, from Android Settings — null leaves the server's stored value alone. */
    private Integer recommendedExpiryDays;
    /** jobId → stamp of every CV PDF already in Android's file cache; the server sends only CVs whose stamp differs. */
    private java.util.Map<String, Long> cachedCvStamps = new java.util.HashMap<>();

    public java.util.Map<String, Long> getCachedCvStamps() { return cachedCvStamps; }
    public void setCachedCvStamps(java.util.Map<String, Long> cachedCvStamps) { this.cachedCvStamps = cachedCvStamps; }

    public boolean isOutboxMode() { return outboxMode; }
    public void setOutboxMode(boolean outboxMode) { this.outboxMode = outboxMode; }
    public String getLastSyncAt() { return lastSyncAt; }
    public void setLastSyncAt(String lastSyncAt) { this.lastSyncAt = lastSyncAt; }
    public List<VacancyStatusUpdateDto> getVacancyStatusUpdates() { return vacancyStatusUpdates; }
    public void setVacancyStatusUpdates(List<VacancyStatusUpdateDto> v) { this.vacancyStatusUpdates = v; }
    public List<FilterEntryDto> getFilterAdds() { return filterAdds; }
    public void setFilterAdds(List<FilterEntryDto> filterAdds) { this.filterAdds = filterAdds; }
    public List<FilterEntryDto> getFilterRemoves() { return filterRemoves; }
    public void setFilterRemoves(List<FilterEntryDto> filterRemoves) { this.filterRemoves = filterRemoves; }
    public List<NoteDto> getNoteUpserts() { return noteUpserts; }
    public void setNoteUpserts(List<NoteDto> noteUpserts) { this.noteUpserts = noteUpserts; }
    public List<Long> getNoteDeletes() { return noteDeletes; }
    public void setNoteDeletes(List<Long> noteDeletes) { this.noteDeletes = noteDeletes; }
    public List<MarkedUpdateDto> getMarkedUpdates() { return markedUpdates; }
    public void setMarkedUpdates(List<MarkedUpdateDto> markedUpdates) { this.markedUpdates = markedUpdates; }
    public List<String> getAcknowledgedVacancyJobIds() { return acknowledgedVacancyJobIds; }
    public void setAcknowledgedVacancyJobIds(List<String> acknowledgedVacancyJobIds) { this.acknowledgedVacancyJobIds = acknowledgedVacancyJobIds; }
    public List<String> getRecommendedClears() { return recommendedClears; }
    public void setRecommendedClears(List<String> recommendedClears) { this.recommendedClears = recommendedClears; }
    public List<KnowledgeBankResolutionDto> getKnowledgeBankResolutions() { return knowledgeBankResolutions; }
    public void setKnowledgeBankResolutions(List<KnowledgeBankResolutionDto> knowledgeBankResolutions) { this.knowledgeBankResolutions = knowledgeBankResolutions; }
    public List<KnowledgeBankInterviewDto> getKnowledgeBankInterviews() { return knowledgeBankInterviews; }
    public void setKnowledgeBankInterviews(List<KnowledgeBankInterviewDto> knowledgeBankInterviews) { this.knowledgeBankInterviews = knowledgeBankInterviews; }
    public List<Long> getLinkedinNotificationDismissals() { return linkedinNotificationDismissals; }
    public void setLinkedinNotificationDismissals(List<Long> linkedinNotificationDismissals) { this.linkedinNotificationDismissals = linkedinNotificationDismissals; }
    public List<Long> getFacebookPostDeletions() { return facebookPostDeletions; }
    public void setFacebookPostDeletions(List<Long> facebookPostDeletions) { this.facebookPostDeletions = facebookPostDeletions; }
    public List<Long> getFacebookPostHidden() { return facebookPostHidden; }
    public void setFacebookPostHidden(List<Long> facebookPostHidden) { this.facebookPostHidden = facebookPostHidden; }
    public List<Long> getFacebookPostUseful() { return facebookPostUseful; }
    public void setFacebookPostUseful(List<Long> facebookPostUseful) { this.facebookPostUseful = facebookPostUseful; }
    public Integer getFacebookPostsDays() { return facebookPostsDays; }
    public void setFacebookPostsDays(Integer facebookPostsDays) { this.facebookPostsDays = facebookPostsDays; }
    public Integer getRecommendedExpiryDays() { return recommendedExpiryDays; }
    public void setRecommendedExpiryDays(Integer recommendedExpiryDays) { this.recommendedExpiryDays = recommendedExpiryDays; }
}

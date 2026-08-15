package com.jobsearcher.web.sync;

import java.util.ArrayList;
import java.util.List;

public class SyncRequest {
    private String lastSyncAt;
    private List<VacancyStatusUpdateDto> vacancyStatusUpdates = new ArrayList<>();
    private List<FilterEntryDto> filterAdds = new ArrayList<>();
    private List<FilterEntryDto> filterRemoves = new ArrayList<>();
    private List<NoteDto> noteUpserts = new ArrayList<>();
    private List<Long> noteDeletes = new ArrayList<>();
    private List<MarkedUpdateDto> markedUpdates = new ArrayList<>();
    private List<String> acknowledgedVacancyJobIds = new ArrayList<>();
    /** Terminal outcomes of AI Assistant dialogues run locally on Android since the last sync. */
    private List<KnowledgeBankResolutionDto> knowledgeBankResolutions = new ArrayList<>();
    /** New "skill gap" captures queued offline from the CV-match Differences pills since the last sync. */
    private List<KnowledgeBankInterviewDto> knowledgeBankInterviews = new ArrayList<>();
    /** Ids of LinkedIn notification-history rows swiped away on Android — same monotonic "flag pushed up, never cleared" idiom as {@link #vacancyStatusUpdates}' dismissed. */
    private List<Long> linkedinNotificationDismissals = new ArrayList<>();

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
    public List<KnowledgeBankResolutionDto> getKnowledgeBankResolutions() { return knowledgeBankResolutions; }
    public void setKnowledgeBankResolutions(List<KnowledgeBankResolutionDto> knowledgeBankResolutions) { this.knowledgeBankResolutions = knowledgeBankResolutions; }
    public List<KnowledgeBankInterviewDto> getKnowledgeBankInterviews() { return knowledgeBankInterviews; }
    public void setKnowledgeBankInterviews(List<KnowledgeBankInterviewDto> knowledgeBankInterviews) { this.knowledgeBankInterviews = knowledgeBankInterviews; }
    public List<Long> getLinkedinNotificationDismissals() { return linkedinNotificationDismissals; }
    public void setLinkedinNotificationDismissals(List<Long> linkedinNotificationDismissals) { this.linkedinNotificationDismissals = linkedinNotificationDismissals; }
}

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

    public SyncResponse(String syncedAt, List<VacancyDto> vacancies, List<String> removedJobIds,
                        List<FilterEntryDto> filterEntries, List<NoteDto> notes,
                        int cvMatchThresholdGreen, int cvMatchThresholdYellowLow, int cvMatchThresholdYellowHigh,
                        List<String> generatedCvJobIds) {
        this.syncedAt = syncedAt;
        this.vacancies = vacancies;
        this.removedJobIds = removedJobIds;
        this.filterEntries = filterEntries;
        this.notes = notes;
        this.cvMatchThresholdGreen = cvMatchThresholdGreen;
        this.cvMatchThresholdYellowLow = cvMatchThresholdYellowLow;
        this.cvMatchThresholdYellowHigh = cvMatchThresholdYellowHigh;
        this.generatedCvJobIds = generatedCvJobIds;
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
}

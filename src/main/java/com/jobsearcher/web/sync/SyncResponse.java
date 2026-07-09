package com.jobsearcher.web.sync;

import java.util.List;

public class SyncResponse {
    private String syncedAt;
    private List<VacancyDto> vacancies;
    private List<FilterEntryDto> filterEntries;
    private List<NoteDto> notes;
    private int cvMatchThresholdGreen;
    private int cvMatchThresholdYellowLow;
    private int cvMatchThresholdYellowHigh;

    public SyncResponse(String syncedAt, List<VacancyDto> vacancies,
                        List<FilterEntryDto> filterEntries, List<NoteDto> notes,
                        int cvMatchThresholdGreen, int cvMatchThresholdYellowLow, int cvMatchThresholdYellowHigh) {
        this.syncedAt = syncedAt;
        this.vacancies = vacancies;
        this.filterEntries = filterEntries;
        this.notes = notes;
        this.cvMatchThresholdGreen = cvMatchThresholdGreen;
        this.cvMatchThresholdYellowLow = cvMatchThresholdYellowLow;
        this.cvMatchThresholdYellowHigh = cvMatchThresholdYellowHigh;
    }

    public String getSyncedAt() { return syncedAt; }
    public List<VacancyDto> getVacancies() { return vacancies; }
    public List<FilterEntryDto> getFilterEntries() { return filterEntries; }
    public List<NoteDto> getNotes() { return notes; }
    public int getCvMatchThresholdGreen() { return cvMatchThresholdGreen; }
    public int getCvMatchThresholdYellowLow() { return cvMatchThresholdYellowLow; }
    public int getCvMatchThresholdYellowHigh() { return cvMatchThresholdYellowHigh; }
}

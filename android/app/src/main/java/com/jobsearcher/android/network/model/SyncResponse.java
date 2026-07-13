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
}

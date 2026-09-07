package com.jobsearcher.android.network.model;

import com.google.gson.annotations.SerializedName;
import java.util.List;

public class SyncRequest {
    @SerializedName("lastSyncAt")            public String lastSyncAt;
    @SerializedName("vacancyStatusUpdates")  public List<VacancyStatusUpdateDto> vacancyStatusUpdates;
    @SerializedName("filterAdds")            public List<FilterEntryDto> filterAdds;
    @SerializedName("filterRemoves")         public List<FilterEntryDto> filterRemoves;
    @SerializedName("noteUpserts")           public List<NoteDto> noteUpserts;
    @SerializedName("noteDeletes")           public List<Long> noteDeletes;
    @SerializedName("markedUpdates")         public List<MarkedUpdateDto> markedUpdates;
    @SerializedName("acknowledgedVacancyJobIds") public List<String> acknowledgedVacancyJobIds;
    @SerializedName("knowledgeBankResolutions")  public List<KnowledgeBankResolutionDto> knowledgeBankResolutions;
    @SerializedName("knowledgeBankInterviews")   public List<KnowledgeBankInterviewDto> knowledgeBankInterviews;
    @SerializedName("linkedinNotificationDismissals") public List<Long> linkedinNotificationDismissals;
    @SerializedName("facebookPostDeletions")          public List<Long> facebookPostDeletions;
    @SerializedName("facebookPostHidden")             public List<Long> facebookPostHidden;
    @SerializedName("facebookPostUseful")             public List<Long> facebookPostUseful;
    /** The FB Groups tab's local "days back" filter — see {@code SyncPreferences#getFacebookPostsDaysFilter()}. */
    @SerializedName("facebookPostsDays")               public Integer facebookPostsDays;
}

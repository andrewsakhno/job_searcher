package com.jobsearcher.android.network.model;

import com.google.gson.annotations.SerializedName;

/** Terminal outcome of an AI Assistant dialogue run locally on the phone — pushed back so the webapp's copy is updated. */
public class KnowledgeBankResolutionDto {
    @SerializedName("entryId")            public Long entryId;
    /** "CONFIRMED" or "SKIPPED". */
    @SerializedName("status")             public String status;
    @SerializedName("aiAssistantResult")  public String aiAssistantResult;
    @SerializedName("dialogueTranscript") public String dialogueTranscript;
}

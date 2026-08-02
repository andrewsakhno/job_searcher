package com.jobsearcher.android.network.model;

import com.google.gson.annotations.SerializedName;

public class KnowledgeBankEntryDto {
    @SerializedName("id")                 public Long id;
    @SerializedName("project")            public String project;
    @SerializedName("skill")              public String skill;
    @SerializedName("description")        public String description;
    @SerializedName("jobId")              public String jobId;
    @SerializedName("vacancyText")        public String vacancyText;
    @SerializedName("dialogueTranscript") public String dialogueTranscript;
    /** {@code DRAFT}/{@code IN_PROGRESS}/{@code GAP}/{@code LEARNT} — see {@code KnowledgeBankEntryEntity#status}. */
    @SerializedName("status")             public String status;
}

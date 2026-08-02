package com.jobsearcher.android.network.model;

import com.google.gson.annotations.SerializedName;

/** One "add a skill gap" submission queued offline from the CV-match Differences pills — wire shape for {@code POST /api/knowledge-bank/interview}, batched into the sync request. */
public class KnowledgeBankInterviewDto {
    @SerializedName("jobId")       public String jobId;
    @SerializedName("skill")       public String skill;
    @SerializedName("project")     public String project;
    @SerializedName("description") public String description;
}

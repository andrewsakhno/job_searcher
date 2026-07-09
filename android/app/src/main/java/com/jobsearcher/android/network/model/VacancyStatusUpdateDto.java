package com.jobsearcher.android.network.model;

import com.google.gson.annotations.SerializedName;

public class VacancyStatusUpdateDto {
    @SerializedName("jobId")     public String jobId;
    @SerializedName("appliedAt") public String appliedAt;
    @SerializedName("dismissed") public Boolean dismissed;
    @SerializedName("recruiter") public String recruiter;
}

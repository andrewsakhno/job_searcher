package com.jobsearcher.android.network.model;

import com.google.gson.annotations.SerializedName;

public class MarkedUpdateDto {
    @SerializedName("jobId")    public String jobId;
    @SerializedName("marked")   public Boolean marked;
    @SerializedName("markedAt") public String markedAt;
}

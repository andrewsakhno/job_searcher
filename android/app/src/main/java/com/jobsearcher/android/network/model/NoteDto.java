package com.jobsearcher.android.network.model;

import com.google.gson.annotations.SerializedName;

public class NoteDto {
    @SerializedName("webappId")   public Long webappId;
    @SerializedName("androidId")  public String androidId;
    @SerializedName("text")       public String text;
    @SerializedName("width")      public Integer width;
    @SerializedName("height")     public Integer height;
    @SerializedName("createdAt")  public String createdAt;
    @SerializedName("updatedAt")  public String updatedAt;
}

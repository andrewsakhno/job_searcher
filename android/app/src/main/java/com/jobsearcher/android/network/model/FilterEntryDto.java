package com.jobsearcher.android.network.model;

import com.google.gson.annotations.SerializedName;

public class FilterEntryDto {
    @SerializedName("filterType") public String filterType;
    @SerializedName("value")      public String value;
    @SerializedName("preferred")  public boolean preferred;
    @SerializedName("addedAt")    public String addedAt;
}

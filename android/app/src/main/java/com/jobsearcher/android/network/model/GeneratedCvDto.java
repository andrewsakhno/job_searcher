package com.jobsearcher.android.network.model;

import com.google.gson.annotations.SerializedName;

/** A CV PDF delivered by sync for the file cache; {@code stamp} is the webapp CV's updatedAt (epoch millis). */
public class GeneratedCvDto {
    @SerializedName("jobId")         public String jobId;
    @SerializedName("stamp")         public long stamp;
    @SerializedName("candidateName") public String candidateName;
    @SerializedName("pdfBase64")     public String pdfBase64;
}

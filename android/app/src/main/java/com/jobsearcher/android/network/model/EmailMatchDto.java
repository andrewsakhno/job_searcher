package com.jobsearcher.android.network.model;

import com.google.gson.annotations.SerializedName;

public class EmailMatchDto {
    @SerializedName("id")                   public Long id;
    @SerializedName("jobId")                public String jobId;
    @SerializedName("gmailMessageId")       public String gmailMessageId;
    @SerializedName("senderEmail")          public String senderEmail;
    @SerializedName("senderDomain")         public String senderDomain;
    @SerializedName("subject")              public String subject;
    @SerializedName("snippet")              public String snippet;
    @SerializedName("classification")       public String classification;
    @SerializedName("classificationReason") public String classificationReason;
    @SerializedName("receivedAt")           public String receivedAt;
}

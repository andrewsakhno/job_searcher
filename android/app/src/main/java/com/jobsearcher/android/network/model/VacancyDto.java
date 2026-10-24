package com.jobsearcher.android.network.model;

import com.google.gson.annotations.SerializedName;
import java.util.List;

public class VacancyDto {
    @SerializedName("jobId")       public String jobId;
    @SerializedName("title")       public String title;
    @SerializedName("company")     public String company;
    @SerializedName("locations")   public List<String> locations;
    @SerializedName("salary")      public String salary;
    @SerializedName("source")      public String source;
    @SerializedName("subSource")   public String subSource;
    @SerializedName("url")         public String url;
    @SerializedName("skills")      public List<String> skills;
    @SerializedName("discoveredAt")    public String discoveredAt;
    @SerializedName("appliedAt")       public String appliedAt;
    @SerializedName("dismissed")       public Boolean dismissed;
    @SerializedName("recruiter")       public String recruiter;
    @SerializedName("lastModifiedAt")  public String lastModifiedAt;
    @SerializedName("duplicateOf")     public String duplicateOf;
    @SerializedName("postedAtLabel")   public String postedAtLabel;
    @SerializedName("cvMatchScore")       public Integer cvMatchScore;
    @SerializedName("cvMatchMatches")     public List<String> cvMatchMatches;
    @SerializedName("cvMatchDifferences") public List<String> cvMatchDifferences;
    @SerializedName("cvMatchComputedAt")  public String cvMatchComputedAt;
    @SerializedName("cvMatchVectorScore")         public Integer cvMatchVectorScore;
    @SerializedName("cvMatchVectorMissingSkills") public List<String> cvMatchVectorMissingSkills;
    @SerializedName("cvMatchVectorComputedAt")    public String cvMatchVectorComputedAt;
    @SerializedName("marked")   public Boolean marked;
    @SerializedName("markedAt") public String markedAt;
    @SerializedName("recommended") public Boolean recommended;
    @SerializedName("imported") public Boolean imported;
    @SerializedName("id") public Long id;
}

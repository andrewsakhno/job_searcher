package com.jobsearcher.android.network.model;

import com.google.gson.annotations.SerializedName;

public class FacebookPostDto {
    @SerializedName("id")           public Long id;
    @SerializedName("groupName")    public String groupName;
    @SerializedName("groupUrl")     public String groupUrl;
    @SerializedName("author")       public String author;
    @SerializedName("authorUrl")    public String authorUrl;
    @SerializedName("text")         public String text;
    @SerializedName("postUrl")      public String postUrl;
    @SerializedName("postedAtText")    public String postedAtText;
    @SerializedName("scrapedAt")       public String scrapedAt;
    @SerializedName("relevanceScore")  public Integer relevanceScore;
    @SerializedName("useful")          public Boolean useful;
}

package com.jobsearcher.web.sync;

public class FacebookPostDto {
    private Long id;
    private String groupName;
    private String groupUrl;
    private String author;
    private String authorUrl;
    private String text;
    private String postUrl;
    private String postedAtText;
    private String scrapedAt;
    private Integer relevanceScore;
    private boolean useful;

    public FacebookPostDto() {}

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getGroupName() { return groupName; }
    public void setGroupName(String groupName) { this.groupName = groupName; }
    public String getGroupUrl() { return groupUrl; }
    public void setGroupUrl(String groupUrl) { this.groupUrl = groupUrl; }
    public String getAuthor() { return author; }
    public void setAuthor(String author) { this.author = author; }
    public String getAuthorUrl() { return authorUrl; }
    public void setAuthorUrl(String authorUrl) { this.authorUrl = authorUrl; }
    public String getText() { return text; }
    public void setText(String text) { this.text = text; }
    public String getPostUrl() { return postUrl; }
    public void setPostUrl(String postUrl) { this.postUrl = postUrl; }
    public String getPostedAtText() { return postedAtText; }
    public void setPostedAtText(String postedAtText) { this.postedAtText = postedAtText; }
    public String getScrapedAt() { return scrapedAt; }
    public void setScrapedAt(String scrapedAt) { this.scrapedAt = scrapedAt; }
    public Integer getRelevanceScore() { return relevanceScore; }
    public void setRelevanceScore(Integer relevanceScore) { this.relevanceScore = relevanceScore; }
    public boolean isUseful() { return useful; }
    public void setUseful(boolean useful) { this.useful = useful; }
}

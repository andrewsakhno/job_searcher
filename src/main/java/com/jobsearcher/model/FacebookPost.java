package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * One post scraped from a Facebook group's feed by {@code chrome-extension/content.js#scrapeFacebookPosts}
 * — MVP, storage-only: no relevance filtering or LLM classification happens yet, see
 * {@code chrome-extension/ARCHITECTURE.md}. Deduplicated on {@link #externalPostId} (Facebook's own
 * post/permalink id), same idea as {@link LinkedinChatMessage}'s per-thread dedup key. {@link #postedAtText}
 * is whatever raw (often relative, e.g. "3h") text the scraper found near the post and is not parsed —
 * {@link #scrapedAt} is the reliable timestamp for "collected in the last 24h" queries for now.
 */
@Entity
@Table(name = "facebook_posts")
public class FacebookPost {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "external_post_id", nullable = false, unique = true)
    private String externalPostId;

    @Column(name = "group_name")
    private String groupName;

    @Column(name = "group_url", columnDefinition = "TEXT")
    private String groupUrl;

    @Column(name = "author")
    private String author;

    @Column(name = "author_url", columnDefinition = "TEXT")
    private String authorUrl;

    @Column(name = "text", nullable = false, columnDefinition = "TEXT")
    private String text;

    @Column(name = "translated_text", columnDefinition = "TEXT")
    private String translatedText;

    /** Non-null while a translate request for this post is queued/running (the {@link com.jobsearcher.service.RateLimiterService} request id) — lets any page load restore the "translating…" button state and re-subscribe to the SSE result, instead of a client-side-only flag that a reload would lose. Cleared once the request finishes (success or failure), see {@code FacebookPostManager}. */
    @Column(name = "translate_task_id")
    private String translateTaskId;

    /** When {@link #translateTaskId} was set — lets a stuck/orphaned task (e.g. a queue row dropped on restart) be treated as stale and re-triggered instead of leaving the button disabled forever. */
    @Column(name = "translate_task_started_at")
    private LocalDateTime translateTaskStartedAt;

    @Column(name = "post_url", columnDefinition = "TEXT")
    private String postUrl;

    @Column(name = "posted_at_text")
    private String postedAtText;

    @Column(name = "scraped_at", nullable = false)
    private LocalDateTime scrapedAt;

    /** Soft-delete flag set from the "FB Groups" table's delete icon — filtered out of the default view, see {@link com.jobsearcher.service.FacebookPostSpecService#build}, and shown with distinct styling when the "Показать удаленные" checkbox is on. */
    @Column(name = "deleted", nullable = false, columnDefinition = "boolean default false")
    private boolean deleted;

    /** 3-6 word LLM-generated gist of {@link #text}, shown as an expandable panel in the "Опубликовано" column — see {@code FacebookPostSummaryService}. In-flight/error state is tracked separately in {@link com.jobsearcher.service.RateLimiterService}'s persisted queue (keyed by this post's id), not on this entity — only the finished result is persisted here. */
    @Column(name = "summary_text", columnDefinition = "TEXT")
    private String summaryText;

    /** Set when the user dismisses a gist via the "×" on the summary panel ({@code FacebookPostManager#clearSummary}). Same "explicitly cleared, leave alone" vs "never analyzed yet" distinction as {@link #relevanceCleared} — only the latter is eligible for the background auto-summarize triggered on ingest (see {@code FacebookPostSummaryService#enqueueIfEligible}). Nullable rather than {@code NOT NULL default false} for the same ddl-auto-on-a-non-empty-table reason as {@link #relevanceCleared}. */
    @Column(name = "summary_cleared")
    private Boolean summaryCleared;

    /** 0-100 "how needed is this post" verdict from {@code FacebookPostRelevanceService}, RAG-grounded on the candidate's tagged {@link com.jobsearcher.model.FacebookTopicTag} topics. Null until analyzed; same in-flight/error-tracked-elsewhere idiom as {@link #summaryText}. */
    @Column(name = "relevance_score")
    private Integer relevanceScore;

    /** Short reason behind {@link #relevanceScore}, shown as the score badge's tooltip. */
    @Column(name = "relevance_reason", columnDefinition = "TEXT")
    private String relevanceReason;

    /** Set when the user dismisses a verdict via the "×" on the relevance badge ({@code FacebookPostManager#clearRelevance}). Distinguishes "explicitly cleared, leave alone" from "never analyzed yet" — both leave {@link #relevanceScore} null, but only the latter is eligible for the background auto-analysis triggered on ingest (see {@code FacebookPostRelevanceService#enqueueIfEligible}). Nullable rather than {@code NOT NULL default false} so {@code ddl-auto=update} can add it to the existing non-empty table without a migration. */
    @Column(name = "relevance_cleared")
    private Boolean relevanceCleared;

    /** Set from Android's FB Groups pill "Скрыть" button ({@code FacebookPostManager#markHidden}) — a lighter signal than {@link #deleted}: the post drops out of every relevance computation ({@link com.jobsearcher.repository.FacebookPostRepository#findIdsMissingRelevance}, {@link com.jobsearcher.service.FacebookPostRelevanceService#enqueueIfEligible}) and out of the Android sync snapshot, but isn't soft-deleted on the webapp's own {@code /fbgroups} page. Nullable for the same ddl-auto-on-a-non-empty-table reason as {@link #relevanceCleared}. */
    @Column(name = "hidden")
    private Boolean hidden;

    /** Set from Android's FB Groups pill "Полезно" button ({@code FacebookPostManager#markUseful}) — a positive relevance signal: marking a post useful pins {@link #relevanceScore} to 100. Nullable for the same ddl-auto-on-a-non-empty-table reason as {@link #relevanceCleared}. */
    @Column(name = "useful")
    private Boolean useful;

    protected FacebookPost() {}

    public FacebookPost(String externalPostId, String groupName, String groupUrl, String author,
                         String authorUrl, String text, String postUrl, String postedAtText) {
        this.externalPostId = externalPostId;
        this.groupName = groupName;
        this.groupUrl = groupUrl;
        this.author = author;
        this.authorUrl = authorUrl;
        this.text = text;
        this.postUrl = postUrl;
        this.postedAtText = postedAtText;
        this.scrapedAt = LocalDateTime.now();
    }

    public Long getId() { return id; }

    public String getExternalPostId() { return externalPostId; }

    public String getGroupName() { return groupName; }

    public String getGroupUrl() { return groupUrl; }

    public String getAuthor() { return author; }

    public String getAuthorUrl() { return authorUrl; }

    public String getText() { return text; }

    public String getTranslatedText() { return translatedText; }

    public void setTranslatedText(String translatedText) { this.translatedText = translatedText; }

    public String getTranslateTaskId() { return translateTaskId; }

    public void setTranslateTaskId(String translateTaskId) { this.translateTaskId = translateTaskId; }

    public LocalDateTime getTranslateTaskStartedAt() { return translateTaskStartedAt; }

    public void setTranslateTaskStartedAt(LocalDateTime translateTaskStartedAt) { this.translateTaskStartedAt = translateTaskStartedAt; }

    public String getPostUrl() { return postUrl; }

    public String getPostedAtText() { return postedAtText; }

    public LocalDateTime getScrapedAt() { return scrapedAt; }

    public boolean isDeleted() { return deleted; }

    public void setDeleted(boolean deleted) { this.deleted = deleted; }

    public String getSummaryText() { return summaryText; }

    public void setSummaryText(String summaryText) { this.summaryText = summaryText; }

    public boolean isSummaryCleared() { return Boolean.TRUE.equals(summaryCleared); }

    public void setSummaryCleared(boolean summaryCleared) { this.summaryCleared = summaryCleared; }

    public Integer getRelevanceScore() { return relevanceScore; }

    public void setRelevanceScore(Integer relevanceScore) { this.relevanceScore = relevanceScore; }

    public String getRelevanceReason() { return relevanceReason; }

    public void setRelevanceReason(String relevanceReason) { this.relevanceReason = relevanceReason; }

    public boolean isRelevanceCleared() { return Boolean.TRUE.equals(relevanceCleared); }

    public void setRelevanceCleared(boolean relevanceCleared) { this.relevanceCleared = relevanceCleared; }

    public boolean isHidden() { return Boolean.TRUE.equals(hidden); }

    public void setHidden(boolean hidden) { this.hidden = hidden; }

    public boolean isUseful() { return Boolean.TRUE.equals(useful); }

    public void setUseful(boolean useful) { this.useful = useful; }
}

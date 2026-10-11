package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * One LinkedIn feed post found by an external LLM through {@code linkedin_search_posts} and explicitly
 * saved with {@code linkedin_save_posts} / {@code linkedin_get_post_details(save=true)}. Root of a
 * tree: its comments live in {@link LinkedinPostComment} (linked by {@code postId}, nested through
 * {@code parentExternalId}). Deduplicated on {@link #externalId} (the post's activity URN id).
 */
@Entity
@Table(name = "linkedin_posts")
public class LinkedinPost {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "external_id", nullable = false, unique = true)
    private String externalId;

    /** The search query that surfaced the post, shown as the pill's subtitle. */
    @Column(name = "search_keywords")
    private String searchKeywords;

    @Column(name = "author")
    private String author;

    @Column(name = "author_url", columnDefinition = "TEXT")
    private String authorUrl;

    @Column(name = "author_headline", columnDefinition = "TEXT")
    private String authorHeadline;

    @Column(name = "text", nullable = false, columnDefinition = "TEXT")
    private String text;

    @Column(name = "post_url", columnDefinition = "TEXT")
    private String postUrl;

    @Column(name = "posted_at_text")
    private String postedAtText;

    @Column(name = "reactions_count")
    private Integer reactionsCount;

    @Column(name = "comments_count")
    private Integer commentsCount;

    @Column(name = "scraped_at", nullable = false)
    private LocalDateTime scrapedAt;

    /** Bumped whenever the comment tree is replaced, so the sync trigger on this table fires for comment-only changes. */
    @Column(name = "comments_synced_at")
    private LocalDateTime commentsSyncedAt;

    /** Soft-delete set from the phone's swipe; nullable so ddl-auto can add it to a non-empty table. */
    @Column(name = "deleted")
    private Boolean deleted;

    protected LinkedinPost() {}

    public LinkedinPost(String externalId) {
        this.externalId = externalId;
        this.scrapedAt = LocalDateTime.now();
    }

    public Long getId() { return id; }
    public String getExternalId() { return externalId; }
    public String getSearchKeywords() { return searchKeywords; }
    public void setSearchKeywords(String searchKeywords) { this.searchKeywords = searchKeywords; }
    public String getAuthor() { return author; }
    public void setAuthor(String author) { this.author = author; }
    public String getAuthorUrl() { return authorUrl; }
    public void setAuthorUrl(String authorUrl) { this.authorUrl = authorUrl; }
    public String getAuthorHeadline() { return authorHeadline; }
    public void setAuthorHeadline(String authorHeadline) { this.authorHeadline = authorHeadline; }
    public String getText() { return text; }
    public void setText(String text) { this.text = text; }
    public String getPostUrl() { return postUrl; }
    public void setPostUrl(String postUrl) { this.postUrl = postUrl; }
    public String getPostedAtText() { return postedAtText; }
    public void setPostedAtText(String postedAtText) { this.postedAtText = postedAtText; }
    public Integer getReactionsCount() { return reactionsCount; }
    public void setReactionsCount(Integer reactionsCount) { this.reactionsCount = reactionsCount; }
    public Integer getCommentsCount() { return commentsCount; }
    public void setCommentsCount(Integer commentsCount) { this.commentsCount = commentsCount; }
    public LocalDateTime getScrapedAt() { return scrapedAt; }
    public LocalDateTime getCommentsSyncedAt() { return commentsSyncedAt; }
    public void setCommentsSyncedAt(LocalDateTime commentsSyncedAt) { this.commentsSyncedAt = commentsSyncedAt; }
    public boolean isDeleted() { return Boolean.TRUE.equals(deleted); }
    public void setDeleted(boolean deleted) { this.deleted = deleted; }
}

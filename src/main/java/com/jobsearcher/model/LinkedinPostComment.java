package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

/**
 * One comment (or reply) under a {@link LinkedinPost}. The tree is flat in the table: a reply points
 * at its parent through {@link #parentExternalId} (null for top-level comments), {@link #position}
 * keeps the on-page order.
 */
@Entity
@Table(name = "linkedin_post_comments", indexes = @Index(name = "ix_linkedin_post_comments_post", columnList = "post_id"))
public class LinkedinPostComment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "post_id", nullable = false)
    private Long postId;

    @Column(name = "external_id")
    private String externalId;

    @Column(name = "parent_external_id")
    private String parentExternalId;

    @Column(name = "author")
    private String author;

    @Column(name = "author_url", columnDefinition = "TEXT")
    private String authorUrl;

    @Column(name = "author_headline", columnDefinition = "TEXT")
    private String authorHeadline;

    @Column(name = "text", columnDefinition = "TEXT")
    private String text;

    @Column(name = "posted_at_text")
    private String postedAtText;

    @Column(name = "likes_count")
    private Integer likesCount;

    @Column(name = "position", nullable = false)
    private int position;

    protected LinkedinPostComment() {}

    public LinkedinPostComment(Long postId, int position) {
        this.postId = postId;
        this.position = position;
    }

    public Long getId() { return id; }
    public Long getPostId() { return postId; }
    public String getExternalId() { return externalId; }
    public void setExternalId(String externalId) { this.externalId = externalId; }
    public String getParentExternalId() { return parentExternalId; }
    public void setParentExternalId(String parentExternalId) { this.parentExternalId = parentExternalId; }
    public String getAuthor() { return author; }
    public void setAuthor(String author) { this.author = author; }
    public String getAuthorUrl() { return authorUrl; }
    public void setAuthorUrl(String authorUrl) { this.authorUrl = authorUrl; }
    public String getAuthorHeadline() { return authorHeadline; }
    public void setAuthorHeadline(String authorHeadline) { this.authorHeadline = authorHeadline; }
    public String getText() { return text; }
    public void setText(String text) { this.text = text; }
    public String getPostedAtText() { return postedAtText; }
    public void setPostedAtText(String postedAtText) { this.postedAtText = postedAtText; }
    public Integer getLikesCount() { return likesCount; }
    public void setLikesCount(Integer likesCount) { this.likesCount = likesCount; }
    public int getPosition() { return position; }
}

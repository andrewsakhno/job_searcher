package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * A candidate-curated relevance signal on a {@link FacebookPost}'s {@code summaryText} gist — set from
 * the "Ключевые темы" table's hover +/- buttons on the FB Groups page's summary pill. Unique on
 * {@link #text}: re-tagging the same gist with a different {@link #positive} flips the existing row
 * rather than accumulating duplicates. {@link #postText} is a snapshot of the originating post's full
 * text taken at tag time, not a live reference to the {@link FacebookPost} row. Read back as grounding
 * context by {@link com.jobsearcher.service.FacebookPostRelevanceService}, which embeds each tag and
 * pulls the {@code k} closest matches to a post into the relevance-scoring prompt, see
 * {@code chrome-extension/ARCHITECTURE.md}.
 */
@Entity
@Table(name = "facebook_topic_tags")
public class FacebookTopicTag {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "text", nullable = false, unique = true, columnDefinition = "TEXT")
    private String text;

    @Column(name = "positive", nullable = false)
    private boolean positive;

    @Column(name = "post_text", columnDefinition = "TEXT")
    private String postText;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    protected FacebookTopicTag() {}

    public FacebookTopicTag(String text, boolean positive, String postText) {
        this.text = text;
        this.positive = positive;
        this.postText = postText;
        this.createdAt = LocalDateTime.now();
    }

    public Long getId() { return id; }

    public String getText() { return text; }

    public boolean isPositive() { return positive; }

    public void setPositive(boolean positive) { this.positive = positive; }

    public String getPostText() { return postText; }

    public void setPostText(String postText) { this.postText = postText; }

    public LocalDateTime getCreatedAt() { return createdAt; }
}

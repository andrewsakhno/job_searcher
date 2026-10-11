package com.jobsearcher.android.db.entity;

import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

/**
 * One LinkedIn post saved on the webapp by an external model's explicit command, mirrored through the
 * outbox/inbox sync as the {@code "linkedin_post"} entity. The comment tree arrives inside the same
 * record and is kept as the raw JSON array in {@link #commentsJson} — it is only ever read as a whole
 * by the post detail screen, so a second table would add nothing.
 */
@Entity(tableName = "linkedin_posts")
public class LinkedinPostEntity {

    @PrimaryKey
    public long id;

    @ColumnInfo(name = "external_id")
    public String externalId;

    @ColumnInfo(name = "search_keywords")
    public String searchKeywords;

    public String author;

    @ColumnInfo(name = "author_url")
    public String authorUrl;

    @ColumnInfo(name = "author_headline")
    public String authorHeadline;

    public String text;

    @ColumnInfo(name = "post_url")
    public String postUrl;

    @ColumnInfo(name = "posted_at_text")
    public String postedAtText;

    @ColumnInfo(name = "reactions_count")
    public Integer reactionsCount;

    @ColumnInfo(name = "comments_count")
    public Integer commentsCount;

    @ColumnInfo(name = "scraped_at")
    public String scrapedAt;

    /** JSON array of {id, parentId, author, authorUrl, authorHeadline, text, postedAtText, likes}; null/"[]" when no comments were fetched. */
    @ColumnInfo(name = "comments_json")
    public String commentsJson;

    /** Set by the swipe gesture; hides the row at once while the outbox record travels to the webapp. */
    @ColumnInfo(name = "pending_delete")
    public boolean pendingDelete;
}

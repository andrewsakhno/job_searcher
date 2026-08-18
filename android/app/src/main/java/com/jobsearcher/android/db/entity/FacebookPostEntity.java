package com.jobsearcher.android.db.entity;

import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

/**
 * One Facebook group post, mirrored from the webapp's {@code facebook_posts} table — recent-window
 * full snapshot on every sync (deleteAll+insertAll, see {@code SyncManager#applyFacebookPosts}),
 * same idiom as {@code LinkedinNotificationEntity} before its actionable/pending-dismiss fields were
 * added. Read-only: no local state, no per-item actions besides opening {@link #postUrl}.
 */
@Entity(tableName = "facebook_posts")
public class FacebookPostEntity {

    @PrimaryKey
    public long id;

    @ColumnInfo(name = "group_name")
    public String groupName;

    @ColumnInfo(name = "group_url")
    public String groupUrl;

    public String author;

    @ColumnInfo(name = "author_url")
    public String authorUrl;

    public String text;

    @ColumnInfo(name = "post_url")
    public String postUrl;

    @ColumnInfo(name = "posted_at_text")
    public String postedAtText;

    @ColumnInfo(name = "scraped_at")
    public String scrapedAt;
}

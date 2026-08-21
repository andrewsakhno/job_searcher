package com.jobsearcher.android.db.entity;

import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

/**
 * One Facebook group post, mirrored from the webapp's {@code facebook_posts} table — recent-window
 * full snapshot on every sync (deleteAll+insertAll, see {@code SyncManager#applyFacebookPosts}),
 * same idiom as {@code LinkedinNotificationEntity} before its actionable/pending-dismiss fields were
 * added. Besides opening {@link #postUrl}, the pill's "Скрыть"/"Полезно" buttons set the
 * {@link #pendingHidden}/{@link #pendingUseful} locally-owned flags below.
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

    @ColumnInfo(name = "relevance_score")
    public Integer relevanceScore;

    /** Set locally by a swipe-to-delete gesture; read by the next sync's push (see {@code SyncRequest#facebookPostDeletions}), never written from a server response — same "locally-owned, resend until it stops coming back" idiom as {@code LinkedinNotificationEntity#pendingDismiss}. */
    @ColumnInfo(name = "pending_delete")
    public boolean pendingDelete;

    /** Set locally by the pill's "Скрыть" button; read by the next sync's push (see {@code SyncRequest#facebookPostHidden}), never written from a server response — same idiom as {@link #pendingDelete}. */
    @ColumnInfo(name = "pending_hidden")
    public boolean pendingHidden;

    /** Set locally by the pill's "Полезно" button; read by the next sync's push (see {@code SyncRequest#facebookPostUseful}), never written from a server response — same idiom as {@link #pendingDelete}. */
    @ColumnInfo(name = "pending_useful")
    public boolean pendingUseful;

    /** Webapp-authoritative "marked useful" flag, mirrored on every sync (see {@code FacebookPostDto#useful}) — lets the "Полезно" button render as already-applied after a refresh confirms the push, since {@link #pendingUseful} resets to false on the next full-replace snapshot. */
    @ColumnInfo(name = "useful")
    public boolean useful;
}

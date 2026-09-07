package com.jobsearcher.android.db.entity;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

/**
 * Local-only smart filter for the "FB Groups" tab — deliberately never touches {@code SyncManager}
 * or the webapp (unlike {@link FilterEntryEntity}, which syncs). Two filter types share this table:
 * {@code "group"} (matches {@code FacebookPostEntity#groupName} alone) and {@code "person"} (matches
 * a specific author only within {@link #groupContext}, since the same name can post in several
 * groups) — see {@code FacebookPostsFragment#isFilteredOut}.
 */
@Entity(tableName = "facebook_group_filters",
        indices = {@Index(value = {"filter_type", "value", "group_context"}, unique = true)})
public class FacebookGroupFilterEntity {

    @PrimaryKey(autoGenerate = true)
    public long id;

    @NonNull
    @ColumnInfo(name = "filter_type")
    public String filterType = "";

    /** Group name (filterType="group") or person/author name (filterType="person"). */
    @NonNull
    public String value = "";

    /** Only set for filterType="person": the group this person's posts are filtered within. */
    @ColumnInfo(name = "group_context")
    public String groupContext;

    /** Include(true)/exclude(false) — mirrors VacancyFilter's semantics; only excludes hide posts today. */
    public boolean preferred;

    @ColumnInfo(name = "added_at")
    public String addedAt;
}

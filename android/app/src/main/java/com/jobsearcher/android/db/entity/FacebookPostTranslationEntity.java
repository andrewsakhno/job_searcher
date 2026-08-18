package com.jobsearcher.android.db.entity;

import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

/**
 * On-device translation cache for a {@link FacebookPostEntity}, keyed by that post's id. Kept in a
 * separate table (not a column on facebook_posts) because facebook_posts is deleteAll+insertAll'd
 * wholesale on every sync — a cached translation would otherwise be wiped as soon as the post
 * resyncs, even though its id and text haven't changed.
 */
@Entity(tableName = "facebook_post_translations")
public class FacebookPostTranslationEntity {

    @PrimaryKey
    public long postId;

    @ColumnInfo(name = "translated_text")
    public String translatedText;

    @ColumnInfo(name = "target_lang")
    public String targetLang;
}

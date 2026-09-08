package com.jobsearcher.android.db.entity;

import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

/**
 * On-device translation cache for a {@link FacebookPostEntity}, keyed by that post's id. Lives in
 * {@code TranslationCacheDatabase}, not {@code AppDatabase} — this is pure derived data (an ML Kit
 * translation, re-creatable on demand), unlike facebook_posts which is the server's source of truth
 * and is deleteAll+insertAll'd wholesale on every sync.
 */
@Entity(tableName = "facebook_post_translations")
public class FacebookPostTranslationEntity {

    @PrimaryKey
    public long postId;

    @ColumnInfo(name = "translated_text")
    public String translatedText;

    @ColumnInfo(name = "target_lang")
    public String targetLang;

    /** Epoch millis this row was written; rows older than {@code TranslationCacheDatabase}'s TTL get purged. */
    @ColumnInfo(name = "translated_at")
    public long translatedAt;
}

package com.jobsearcher.android.db.dao;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import com.jobsearcher.android.db.entity.FacebookPostTranslationEntity;

@Dao
public interface FacebookPostTranslationDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsert(FacebookPostTranslationEntity translation);

    @Query("SELECT * FROM facebook_post_translations WHERE postId = :postId LIMIT 1")
    FacebookPostTranslationEntity find(long postId);

    @Query("DELETE FROM facebook_post_translations WHERE translated_at < :cutoffMillis")
    void deleteOlderThan(long cutoffMillis);
}

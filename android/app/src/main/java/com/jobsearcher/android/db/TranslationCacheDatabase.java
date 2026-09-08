package com.jobsearcher.android.db;

import android.content.Context;

import androidx.room.Database;
import androidx.room.Room;
import androidx.room.RoomDatabase;

import com.jobsearcher.android.db.dao.FacebookPostTranslationDao;
import com.jobsearcher.android.db.entity.FacebookPostTranslationEntity;

import java.io.File;
import java.util.concurrent.TimeUnit;

/**
 * On-device translation cache, deliberately kept out of {@link AppDatabase}: its file lives under
 * {@link Context#getCacheDir()} instead of the app's persistent databases/ dir, so Android counts
 * it toward the app's "Cache" storage bucket — reclaimable by the OS under storage pressure, and by
 * the user's own Settings > Storage > "Clear cache" — instead of "App data". The content here is
 * pure derived data (an ML Kit translation, re-creatable on demand at no cost beyond re-running the
 * translation), unlike AppDatabase's tables, which are either the server's source of truth or
 * user-authored local state that must never be silently dropped.
 */
@Database(entities = {FacebookPostTranslationEntity.class}, version = 1, exportSchema = false)
public abstract class TranslationCacheDatabase extends RoomDatabase {

    private static final long TTL_MILLIS = TimeUnit.DAYS.toMillis(3);

    private static volatile TranslationCacheDatabase instance;

    public abstract FacebookPostTranslationDao facebookPostTranslationDao();

    public static TranslationCacheDatabase get(Context context) {
        if (instance == null) {
            synchronized (TranslationCacheDatabase.class) {
                if (instance == null) {
                    File dbFile = new File(context.getApplicationContext().getCacheDir(), "translation_cache.db");
                    instance = Room.databaseBuilder(
                            context.getApplicationContext(),
                            TranslationCacheDatabase.class,
                            dbFile.getAbsolutePath())
                        // Pure cache: losing rows on a schema bump costs nothing, so a destructive
                        // wipe-and-recreate is fine in place of hand-written Migrations.
                        .fallbackToDestructiveMigration()
                        .build();
                }
            }
        }
        return instance;
    }

    /** Deletes translations older than the TTL. Caller must run this off the main thread. */
    public void purgeExpired() {
        facebookPostTranslationDao().deleteOlderThan(System.currentTimeMillis() - TTL_MILLIS);
    }
}

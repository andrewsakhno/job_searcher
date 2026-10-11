package com.jobsearcher.android;

import android.app.Application;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.work.Configuration;

import com.google.android.material.color.DynamicColors;
import com.jobsearcher.android.cache.CvFileCache;
import com.jobsearcher.android.db.AppDatabase;
import com.jobsearcher.android.prefs.SyncPreferences;
import com.jobsearcher.android.sync.InboxProcessor;
import com.jobsearcher.android.sync.SyncClock;
import com.jobsearcher.android.ui.BackgroundPriorityExecutors;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;

/**
 * Provides on-demand WorkManager initialization. The default {@code androidx.startup}
 * initializer is disabled in the manifest ({@code tools:node="remove"}), so WorkManager
 * is initialized lazily on first {@code getInstance()} via this {@link Configuration.Provider}.
 */
public class JobSearcherApp extends Application implements Configuration.Provider {

    private static final String TAG = "JobSearcherApp";

    @Override
    public void onCreate() {
        super.onCreate();
        // Material You: applies the device wallpaper-derived color scheme to every activity's
        // Theme.Material3 base on API 31+; no-op (falls back to the static theme) below that.
        DynamicColors.applyToActivitiesIfAvailable(this);
        SyncClock.init(new SyncPreferences(this));
        // Finish applying any received-but-unprocessed sync records left over from a previous run.
        InboxProcessor.requestDrain(this, null);
        purgeOrphanedCvFiles();
    }

    /** Deletes cached CV PDFs whose vacancy is no longer in the local database (off the main thread). */
    private void purgeOrphanedCvFiles() {
        ExecutorService cleanup = BackgroundPriorityExecutors.newSingleThread("cv-cache-cleanup");
        cleanup.execute(() -> {
            try {
                Set<String> vacancyIds = new HashSet<>(AppDatabase.get(this).vacancyDao().getAllJobIds());
                int removed = new CvFileCache(this).retainOnly(vacancyIds);
                if (removed > 0) Log.i(TAG, "Removed " + removed + " orphaned CV file(s)");
            } catch (Exception e) {
                Log.w(TAG, "Orphaned CV cleanup failed", e);
            }
        });
        cleanup.shutdown();
    }

    @NonNull
    @Override
    public Configuration getWorkManagerConfiguration() {
        return new Configuration.Builder().build();
    }
}

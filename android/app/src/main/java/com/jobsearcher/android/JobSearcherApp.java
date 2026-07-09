package com.jobsearcher.android;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.work.Configuration;

/**
 * Provides on-demand WorkManager initialization. The default {@code androidx.startup}
 * initializer is disabled in the manifest ({@code tools:node="remove"}), so WorkManager
 * is initialized lazily on first {@code getInstance()} via this {@link Configuration.Provider}.
 */
public class JobSearcherApp extends Application implements Configuration.Provider {

    @NonNull
    @Override
    public Configuration getWorkManagerConfiguration() {
        return new Configuration.Builder().build();
    }
}

package com.jobsearcher.android;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.work.Configuration;

import com.google.android.material.color.DynamicColors;

/**
 * Provides on-demand WorkManager initialization. The default {@code androidx.startup}
 * initializer is disabled in the manifest ({@code tools:node="remove"}), so WorkManager
 * is initialized lazily on first {@code getInstance()} via this {@link Configuration.Provider}.
 */
public class JobSearcherApp extends Application implements Configuration.Provider {

    @Override
    public void onCreate() {
        super.onCreate();
        // Material You: applies the device wallpaper-derived color scheme to every activity's
        // Theme.Material3 base on API 31+; no-op (falls back to the static theme) below that.
        DynamicColors.applyToActivitiesIfAvailable(this);
    }

    @NonNull
    @Override
    public Configuration getWorkManagerConfiguration() {
        return new Configuration.Builder().build();
    }
}

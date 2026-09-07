package com.jobsearcher.android.ui;

import android.os.Process;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Factory for single-thread executors that run at Android's background OS scheduling priority.
 * Plain {@code Thread.setPriority} (Java's priority hint) does not affect Android's CPU
 * scheduler on its own — {@link Process#setThreadPriority} is what actually deprioritizes a
 * thread against the UI thread, which is the property every lazy list-loading screen in this
 * app relies on (see android/ARCHITECTURE.md's "List loading principle").
 */
public final class BackgroundPriorityExecutors {
    private BackgroundPriorityExecutors() {}

    public static ExecutorService newSingleThread(String threadName) {
        return Executors.newSingleThreadExecutor(r -> new Thread(() -> {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
            r.run();
        }, threadName));
    }
}

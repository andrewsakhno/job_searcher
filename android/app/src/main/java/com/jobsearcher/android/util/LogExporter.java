package com.jobsearcher.android.util;

import android.content.Context;
import android.os.Process;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Captures this app's own logcat buffer (Android restricts non-system apps to their own UID's
 * messages by default, so no READ_LOGS permission is needed) into a plain-text file for the
 * Settings screen's "Share log" action.
 */
public final class LogExporter {

    private LogExporter() {}

    /** Runs {@code logcat -d}, filtered to this process, and writes the output into the app's cache dir. */
    public static File exportToCacheFile(Context context) throws IOException {
        String filename = "device-log-" +
            new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".txt";
        File outFile = new File(context.getCacheDir(), filename);

        java.lang.Process logcatProcess = Runtime.getRuntime()
            .exec(new String[]{"logcat", "-d", "-v", "time", "--pid=" + Process.myPid()});
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(logcatProcess.getInputStream()));
             FileWriter writer = new FileWriter(outFile)) {
            String line;
            while ((line = reader.readLine()) != null) {
                writer.write(line);
                writer.write('\n');
            }
        } finally {
            logcatProcess.destroy();
        }
        return outFile;
    }

    /** Clears the on-device logcat buffer — called after a successful upload so the next "Share log" doesn't resend already-shared lines. */
    public static void clearLogcatBuffer() throws IOException {
        java.lang.Process clearProcess = Runtime.getRuntime().exec(new String[]{"logcat", "-c"});
        try {
            clearProcess.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            clearProcess.destroy();
        }
    }
}

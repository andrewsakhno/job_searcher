package com.jobsearcher.android.cache;

import android.content.Context;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * File cache of the webapp-rendered CV PDFs, under {@code getCacheDir()/cv} (reclaimable by the OS
 * and "Clear cache"). One file per vacancy, named {@code <jobId>@<stamp>@<candidateName>.pdf}
 * (each part URI-encoded, so '@' is an unambiguous separator): the stamp is the webapp CV's
 * updatedAt, which lets sync send only new/changed PDFs without any Room column.
 */
public class CvFileCache {

    private static final String DIR_NAME = "cv";
    private static final String EXTENSION = ".pdf";
    private static final String SEPARATOR = "@";
    private static final int PART_COUNT = 3;
    private static final int IDX_JOB_ID = 0;
    private static final int IDX_STAMP = 1;
    private static final int IDX_NAME = 2;

    /** A cached file decoded back into its parts. */
    public static final class Entry {
        public final File file;
        public final String jobId;
        public final long stamp;
        public final String candidateName;

        Entry(File file, String jobId, long stamp, String candidateName) {
            this.file = file;
            this.jobId = jobId;
            this.stamp = stamp;
            this.candidateName = candidateName;
        }
    }

    private final File dir;

    public CvFileCache(Context context) {
        this.dir = new File(context.getCacheDir(), DIR_NAME);
    }

    /** jobId → stamp of every valid cached file; sent to the webapp so it only returns what differs. */
    public synchronized Map<String, Long> stamps() {
        Map<String, Long> result = new HashMap<>();
        for (Entry e : entries()) result.put(e.jobId, e.stamp);
        return result;
    }

    /** The cached PDF for {@code jobId}, or null. */
    public synchronized Entry find(String jobId) {
        for (Entry e : entries()) if (e.jobId.equals(jobId)) return e;
        return null;
    }

    /** Writes a PDF atomically (temp file + rename) and drops any older file for the same jobId. */
    public synchronized void store(String jobId, long stamp, String candidateName, byte[] bytes) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create " + dir);
        File target = new File(dir, fileName(jobId, stamp, candidateName));
        File temp = new File(dir, target.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(temp)) {
            out.write(bytes);
        }
        if (!temp.renameTo(target)) {
            temp.delete();
            throw new IOException("Cannot rename to " + target);
        }
        for (Entry e : entries()) {
            if (e.jobId.equals(jobId) && !e.file.equals(target)) e.file.delete();
        }
    }

    /**
     * Deletes every file whose jobId is not in {@code validJobIds}, plus unparseable leftovers
     * (e.g. interrupted temp files). Returns how many files were removed.
     */
    public synchronized int retainOnly(Set<String> validJobIds) {
        File[] files = dir.listFiles();
        if (files == null) return 0;
        int removed = 0;
        for (File f : files) {
            Entry e = parse(f);
            if ((e == null || !validJobIds.contains(e.jobId)) && f.delete()) removed++;
        }
        return removed;
    }

    private java.util.List<Entry> entries() {
        java.util.List<Entry> result = new java.util.ArrayList<>();
        File[] files = dir.listFiles();
        if (files == null) return result;
        for (File f : files) {
            Entry e = parse(f);
            if (e != null) result.add(e);
        }
        return result;
    }

    private static String fileName(String jobId, long stamp, String candidateName) {
        return Uri.encode(jobId) + SEPARATOR + stamp + SEPARATOR + Uri.encode(candidateName) + EXTENSION;
    }

    private static Entry parse(File f) {
        String name = f.getName();
        if (!name.endsWith(EXTENSION)) return null;
        String[] parts = name.substring(0, name.length() - EXTENSION.length()).split(SEPARATOR, -1);
        if (parts.length != PART_COUNT) return null;
        try {
            return new Entry(f, Uri.decode(parts[IDX_JOB_ID]), Long.parseLong(parts[IDX_STAMP]),
                Uri.decode(parts[IDX_NAME]));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}

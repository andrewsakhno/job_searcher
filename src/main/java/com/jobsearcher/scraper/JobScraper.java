package com.jobsearcher.scraper;

import com.jobsearcher.model.JobPosting;

import java.util.List;
import java.util.Optional;

public interface JobScraper {
    List<JobPosting> fetchJobs();

    default boolean isRefreshAvailable() {
        return false;
    }

    default Optional<JobPosting> fetchSingleJob(String jobId, String url) {
        return Optional.empty();
    }

    default String getName() {
        return getClass().getSimpleName().replace("ScraperService", "");
    }

    /**
     * Safe identifier derived from {@link #getName()} — used as the
     * suffix of this scraper's staging table (e.g. {@code staging_jobs_<key>}).
     * Lowercases, collapses any non-alphanumeric runs into '_', trims edges.
     * E.g. "JustJoinIt" → "justjoinit", "ITDS Polska" → "itds_polska".
     */
    default String getKey() {
        return getName().toLowerCase()
                .replaceAll("[^a-z0-9]+", "_")
                .replaceAll("^_+|_+$", "");
    }
}

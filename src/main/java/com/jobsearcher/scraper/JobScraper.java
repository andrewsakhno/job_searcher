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

    /**
     * True if this scraper can fetch a single-job description directly from the given URL,
     * regardless of which scraper originally discovered the posting. Used as a fallback by
     * {@code CvMatchService.refreshBeforeScore} when an aggregator (e.g. FreeHire) surfaces a
     * job whose own API has no description text, but whose URL points to a site this app
     * scrapes directly (e.g. NoFluffJobs) and can pull the real description from.
     */
    default boolean supportsUrl(String url) {
        return false;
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

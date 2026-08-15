package com.jobsearcher.service;

import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.scraper.JobScraper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Best-effort lazy backfill of a {@link JobPosting}'s description, shared by every flow that needs
 * vacancy text but may only have a card-summary row from the periodic listing scrape ({@link CvMatchService},
 * {@link VacancyDeviationService}) — most sources don't carry a description on the listing pass, only
 * via a single-job fetch ({@link JobScraper#fetchSingleJob}). Runs inside the caller's async worker
 * thread, so a flaky/slow/rate-limited fetch never surfaces as a request-thread error: if the scraper
 * doesn't support single-job refresh, or the fetch fails, or it returns no description, whatever text
 * is already stored (possibly none) is returned as-is.
 */
@Service
public class VacancyDescriptionRefresher {

    private static final Logger log = LoggerFactory.getLogger(VacancyDescriptionRefresher.class);

    private final JobPostingManager jobPostingManager;
    private final List<JobScraper> scrapers;

    public VacancyDescriptionRefresher(JobPostingManager jobPostingManager, List<JobScraper> scrapers) {
        this.jobPostingManager = jobPostingManager;
        this.scrapers = scrapers;
    }

    public JobPosting ensureDescription(JobPosting job) {
        String url = job.getUrl();
        if (url == null || url.isBlank()) return job;

        JobScraper primary = null;
        for (JobScraper scraper : scrapers) {
            if (!scraper.getName().equals(job.getSource())) continue;
            primary = scraper;
            try {
                var fresh = scraper.fetchSingleJob(job.getJobId(), url);
                if (fresh.isPresent()) {
                    job = jobPostingManager.refreshJobInPlace(job, fresh.get());
                }
            } catch (Exception e) {
                log.warn("Description refresh failed for jobId={}: {}", job.getJobId(), e.getMessage());
            }
            break;
        }

        job = refreshFromOriginSite(job, url, primary);
        return job;
    }

    /**
     * Some aggregators (e.g. FreeHire) surface a job whose own API has no description text, and/or
     * whose own {@code skills} tags are a thin generic list (e.g. just "ai, api, c, cpp"), even
     * though the URL points to a site this app scrapes directly and has richer data for (e.g.
     * NoFluffJobs' structured must-have/nice-to-have/language requirements — see
     * {@code NoFluffJobsScraperService#parseSkills}). Tries any other registered scraper that
     * recognizes the URL ({@link JobScraper#supportsUrl}): fills in the description only if the
     * job's own is blank, and always unions in any origin skill tags the job doesn't already have
     * ({@link com.jobsearcher.manager.JobPostingManager#mergeOriginSkills}) — so aggregator-sourced
     * "must have"s that never made it into the aggregator's own tag list still surface. jobId/
     * source/title stay as discovered either way.
     */
    private JobPosting refreshFromOriginSite(JobPosting job, String url, JobScraper exclude) {
        boolean needsDescription = job.getDescription() == null || job.getDescription().isBlank();
        for (JobScraper scraper : scrapers) {
            if (scraper == exclude || !scraper.supportsUrl(url)) continue;
            try {
                var fresh = scraper.fetchSingleJob(job.getJobId(), url);
                if (fresh.isEmpty()) break;
                JobPosting origin = fresh.get();

                if (needsDescription && origin.getDescription() != null && !origin.getDescription().isBlank()) {
                    job.setDescription(origin.getDescription());
                    job = jobPostingManager.save(job);
                }
                job = jobPostingManager.mergeOriginSkills(job, origin.getSkills());
            } catch (Exception e) {
                log.warn("Origin-site refresh failed for jobId={} via {}: {}",
                        job.getJobId(), scraper.getName(), e.getMessage());
            }
            break;
        }
        return job;
    }
}

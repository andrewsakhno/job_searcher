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

        if (job.getDescription() == null || job.getDescription().isBlank()) {
            job = refreshFromOriginSite(job, url, primary);
        }
        return job;
    }

    /**
     * Some aggregators (e.g. FreeHire) surface a job whose own API has no description text, even
     * though the URL points to a site this app scrapes directly and has full content for (e.g.
     * NoFluffJobs). When the job's own scraper leaves the description blank, try any other
     * registered scraper that recognizes the URL ({@link JobScraper#supportsUrl}) and borrow its
     * description — only the description, so the job's jobId/source/title stay as discovered.
     */
    private JobPosting refreshFromOriginSite(JobPosting job, String url, JobScraper exclude) {
        for (JobScraper scraper : scrapers) {
            if (scraper == exclude || !scraper.supportsUrl(url)) continue;
            try {
                var fresh = scraper.fetchSingleJob(job.getJobId(), url);
                if (fresh.isPresent() && fresh.get().getDescription() != null && !fresh.get().getDescription().isBlank()) {
                    job.setDescription(fresh.get().getDescription());
                    return jobPostingManager.save(job);
                }
            } catch (Exception e) {
                log.warn("Origin-site description fallback failed for jobId={} via {}: {}",
                        job.getJobId(), scraper.getName(), e.getMessage());
            }
            break;
        }
        return job;
    }
}

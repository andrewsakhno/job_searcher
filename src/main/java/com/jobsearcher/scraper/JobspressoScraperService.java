package com.jobsearcher.scraper;

import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Scraper for jobspresso.co — curated remote board on WP Job Manager; reads the plugin's
 * AJAX listings endpoint (the RSS feed only exposes the latest 10 items).
 */
@Service
public class JobspressoScraperService implements JobScraper {

    private static final WpJobManagerSite SITE = new WpJobManagerSite(
            "Jobspresso", "jobspresso",
            "https://jobspresso.co/jm-ajax/get_listings/?filter_job_type%5B%5D=developer");

    private final JobSearcherProperties properties;
    private final WpJobManagerListingClient client;

    public JobspressoScraperService(JobSearcherProperties properties, WpJobManagerListingClient client) {
        this.properties = properties;
        this.client = client;
    }

    @Override
    public String getName() { return SITE.name(); }

    @Override
    public List<JobPosting> fetchJobs() {
        return client.fetchJobs(SITE, properties.getScrapers().getJobspresso());
    }
}

package com.jobsearcher.scraper;

import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Scraper for euremotejobs.com — Europe-friendly remote board on WP Job Manager.
 * The RSS feed is blocked (401), so the plugin's AJAX listings endpoint is used instead.
 */
@Service
public class EuRemoteJobsScraperService implements JobScraper {

    private static final WpJobManagerSite SITE = new WpJobManagerSite(
            "EuRemoteJobs", "euremotejobs",
            "https://euremotejobs.com/jm-ajax/get_listings/?search_categories%5B%5D=engineering");

    private final JobSearcherProperties properties;
    private final WpJobManagerListingClient client;

    public EuRemoteJobsScraperService(JobSearcherProperties properties, WpJobManagerListingClient client) {
        this.properties = properties;
        this.client = client;
    }

    @Override
    public String getName() { return SITE.name(); }

    @Override
    public List<JobPosting> fetchJobs() {
        return client.fetchJobs(SITE, properties.getScrapers().getEuremotejobs());
    }
}

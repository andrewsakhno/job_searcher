package com.jobsearcher.scraper;

import com.jobsearcher.model.JobPosting;

import java.util.List;

public interface JobScraper {
    List<JobPosting> fetchJobs();

    default String getName() {
        return getClass().getSimpleName().replace("ScraperService", "");
    }
}

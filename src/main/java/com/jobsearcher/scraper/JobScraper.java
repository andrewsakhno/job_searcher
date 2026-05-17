package com.jobsearcher.scraper;

import com.jobsearcher.model.JobPosting;

import java.util.List;

public interface JobScraper {
    List<JobPosting> fetchJobs();
}

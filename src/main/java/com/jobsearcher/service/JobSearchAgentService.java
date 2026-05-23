package com.jobsearcher.service;

import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.repository.JobPostingRepository;
import com.jobsearcher.scraper.JobScraper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class JobSearchAgentService {

    private static final Logger log = LoggerFactory.getLogger(JobSearchAgentService.class);

    private final List<JobScraper> scrapers;
    private final JobPostingRepository repository;
    private final TelegramNotificationService telegramService;
    private final JobSearcherProperties properties;
    private final JobFilterService jobFilterService;

    public JobSearchAgentService(List<JobScraper> scrapers,
                                 JobPostingRepository repository,
                                 TelegramNotificationService telegramService,
                                 JobSearcherProperties properties,
                                 JobFilterService jobFilterService) {
        this.scrapers = scrapers;
        this.repository = repository;
        this.telegramService = telegramService;
        this.properties = properties;
        this.jobFilterService = jobFilterService;
    }

    @Scheduled(
            fixedDelayString = "${job-searcher.schedule.fixed-delay:3600000}",
            initialDelay = 10_000
    )
    @Transactional
    public void executeSearchCycle() {
        if (!properties.getSchedule().isEnabled()) {
            log.debug("Scheduled search is disabled, skipping.");
            return;
        }
        runSearch();
    }

    @Transactional
    public int runSearch() {
        log.info("Starting job search cycle. Filter: \"{}\"", properties.getSearch().getFilter());

        List<JobPosting> candidates = scrapers.stream()
                .flatMap(scraper -> scraper.fetchJobs().stream())
                .toList();

        List<JobPosting> filteredCandidates = candidates.stream()
                .filter(jobFilterService::shouldInclude)
                .toList();

        int saved = 0;
        for (JobPosting job : filteredCandidates) {
            if (repository.existsById(job.getJobId())) {
                if (job.getSkills() != null && !job.getSkills().isBlank()) {
                    repository.updateSkillsIfMissing(job.getJobId(), job.getSkills());
                }
                continue;
            }
            repository.save(job);
            telegramService.sendJobNotification(job);
            saved++;
        }

        log.info("Cycle complete. Checked {} offers, found {} matching, saved {} new jobs.",
                candidates.size(), filteredCandidates.size(), saved);
        return saved;
    }
}

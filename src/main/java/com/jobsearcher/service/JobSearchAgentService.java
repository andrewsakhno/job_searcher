package com.jobsearcher.service;

import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.SearchRun;
import com.jobsearcher.repository.JobPostingRepository;
import com.jobsearcher.repository.SearchRunRepository;
import com.jobsearcher.scraper.JobScraper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Service
public class JobSearchAgentService {

    private static final Logger log = LoggerFactory.getLogger(JobSearchAgentService.class);

    private final List<JobScraper> scrapers;
    private final JobPostingRepository repository;
    private final SearchRunRepository searchRunRepository;
    private final TelegramNotificationService telegramService;
    private final JobSearcherProperties properties;
    private final JobFilterService jobFilterService;

    public JobSearchAgentService(List<JobScraper> scrapers,
                                 JobPostingRepository repository,
                                 SearchRunRepository searchRunRepository,
                                 TelegramNotificationService telegramService,
                                 JobSearcherProperties properties,
                                 JobFilterService jobFilterService) {
        this.scrapers = scrapers;
        this.repository = repository;
        this.searchRunRepository = searchRunRepository;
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

        LocalDateTime runAt = LocalDateTime.now();
        List<JobPosting> candidates = new ArrayList<>();
        for (JobScraper scraper : scrapers) {
            List<JobPosting> scraperJobs = scraper.fetchJobs();
            searchRunRepository.save(new SearchRun(scraper.getName(), runAt, scraperJobs.size()));
            candidates.addAll(scraperJobs);
        }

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
            if (job.getTitle() != null && !job.getTitle().isBlank()
                    && job.getCompany() != null && !job.getCompany().isBlank()) {
                repository.findPrimaryId(job.getTitle(), job.getCompany(), job.getJobId())
                        .ifPresent(job::setDuplicateOf);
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

package com.jobsearcher.scraper;

import com.fasterxml.jackson.databind.JsonNode;
import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JobType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Scraper for hirehi.ru — IT job aggregator (own postings + hh/Telegram/LinkedIn/company sites).
 * Uses the site's public search endpoint {@code /api/search/jobs}; filters (category, search,
 * format, level) live in the configured URL, {@code page}/{@code limit}/{@code sort=date} are
 * appended here. The job page is {@code /{category}/{slug}-{id}}; any slug redirects to the
 * canonical one, so a fixed placeholder slug is used.
 */
@Service
public class HireHiScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(HireHiScraperService.class);
    private static final String BASE_URL = "https://hirehi.ru";
    private static final String DEFAULT_URL = BASE_URL + "/api/search/jobs?category=development&search=java";
    private static final String JOB_SLUG_PLACEHOLDER = "vacancy";
    private static final String DEFAULT_CATEGORY = "development";
    private static final int PAGE_SIZE = 50;
    private static final int MAX_PAGES = 10;
    private static final String REMOTE = "Remote";
    private static final String REMOTE_FORMAT_PREFIX = "удалённо";

    private final JobSearcherProperties properties;
    private final ScraperHttpClient http;

    public HireHiScraperService(JobSearcherProperties properties, ScraperHttpClient http) {
        this.properties = properties;
        this.http = http;
    }

    @Override
    public String getName() { return "HireHi"; }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getHirehi();
        if (!config.isEnabled()) return List.of();

        List<String> urls = config.getUrls().isEmpty() ? List.of(DEFAULT_URL) : config.getUrls();
        LocalDate cutoff = config.getMaxAgeDays() > 0 ? LocalDate.now().minusDays(config.getMaxAgeDays()) : null;
        List<JobPosting> result = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();

        for (String url : urls) {
            int parsed = 0;
            for (int page = 1; page <= MAX_PAGES; page++) {
                JsonNode body = http.getJson(getName(), url + (url.contains("?") ? "&" : "?")
                        + "sort=date&limit=" + PAGE_SIZE + "&page=" + page);
                if (body == null || !body.path("jobs").isArray()) break;

                int fresh = 0;
                for (JsonNode node : body.path("jobs")) {
                    JobPosting job = parse(node, cutoff);
                    if (job == null) continue;
                    fresh++;
                    if (seenIds.add(job.getJobId())) {
                        result.add(job);
                        parsed++;
                    }
                }
                if (fresh == 0 || !body.path("has_more").asBoolean(false)) break;
            }
            log.info("HireHi: [{}] → {} jobs", url, parsed);
        }

        log.info("HireHi: total {} jobs across {} URLs", result.size(), urls.size());
        return result;
    }

    private JobPosting parse(JsonNode node, LocalDate cutoff) {
        String id = node.path("id").asText("");
        String title = node.path("title").asText("").trim();
        if (id.isBlank() || title.isBlank()) return null;

        String createdAt = node.path("created_at").asText(null);
        Optional<LocalDate> posted = PostedDateLabelParser.parseIsoDate(createdAt);
        if (PostedDateLabelParser.isOlderThan(posted, cutoff)) return null;

        // "format" is e.g. "удалённо", "удалённо по РФ", "гибрид", "офис" — keep the raw value as a location hint.
        String format = node.path("format").asText("").trim();
        List<String> locations = new ArrayList<>();
        if (format.startsWith(REMOTE_FORMAT_PREFIX)) locations.add(REMOTE);
        if (!format.isBlank()) locations.add(format);

        String category = node.path("category").asText(DEFAULT_CATEGORY);
        String company = node.path("company").asText("").trim();
        // Missing salary comes back as a placeholder phrase ("зп не указана") — keep only values with digits.
        String salary = node.path("salary").asText("").trim();
        boolean salaryMissing = !salary.matches(".*\\d.*");

        JobPosting job = new JobPosting();
        job.setJobId("hirehi-" + id);
        job.setTitle(title);
        job.setCompany(company.isBlank() ? null : company);
        job.setLocations(locations);
        job.setUrl(BASE_URL + "/" + category + "/" + JOB_SLUG_PLACEHOLDER + "-" + id);
        job.setSource(getName());
        job.setSalary(salaryMissing ? null : salary);
        job.setPostedAtLabel(createdAt);
        job.setJobType(JobType.VACANCY);
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }
}

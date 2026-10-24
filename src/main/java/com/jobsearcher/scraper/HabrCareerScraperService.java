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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Scraper for career.habr.com (Хабр Карьера) — uses the site's own frontend JSON endpoint
 * {@code /api/frontend/vacancies} (no auth). Filters (q, remote, qid, s[]) live in the configured
 * URL; {@code page} is appended here and paging follows {@code meta.totalPages}, stopping early
 * once a page (sorted by date) has nothing within {@code maxAgeDays}.
 */
@Service
public class HabrCareerScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(HabrCareerScraperService.class);
    private static final String BASE_URL = "https://career.habr.com";
    private static final String DEFAULT_URL = BASE_URL + "/api/frontend/vacancies?q=java&type=all&remote=true&sort=date";
    private static final int MAX_PAGES = 20;
    private static final String REMOTE = "Remote";

    private final JobSearcherProperties properties;
    private final ScraperHttpClient http;

    public HabrCareerScraperService(JobSearcherProperties properties, ScraperHttpClient http) {
        this.properties = properties;
        this.http = http;
    }

    @Override
    public String getName() { return "HabrCareer"; }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getHabrcareer();
        if (!config.isEnabled()) return List.of();

        List<String> urls = config.getUrls().isEmpty() ? List.of(DEFAULT_URL) : config.getUrls();
        LocalDate cutoff = config.getMaxAgeDays() > 0 ? LocalDate.now().minusDays(config.getMaxAgeDays()) : null;
        List<JobPosting> result = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();

        for (String url : urls) {
            int parsed = 0;
            for (int page = 1; page <= MAX_PAGES; page++) {
                JsonNode body = http.getJson(getName(), url + (url.contains("?") ? "&" : "?") + "page=" + page);
                if (body == null || !body.path("list").isArray()) break;

                int fresh = 0;
                for (JsonNode node : body.path("list")) {
                    JobPosting job = parse(node, cutoff);
                    if (job == null) continue;
                    fresh++;
                    if (seenIds.add(job.getJobId())) {
                        result.add(job);
                        parsed++;
                    }
                }
                if (fresh == 0 || page >= body.path("meta").path("totalPages").asInt(1)) break;
            }
            log.info("HabrCareer: [{}] → {} jobs", url, parsed);
        }

        log.info("HabrCareer: total {} jobs across {} URLs", result.size(), urls.size());
        return result;
    }

    private JobPosting parse(JsonNode node, LocalDate cutoff) {
        String id = node.path("id").asText("");
        String title = node.path("title").asText("").trim();
        if (id.isBlank() || title.isBlank() || node.path("archived").asBoolean(false)) return null;

        String publishedAt = node.path("publishedDate").path("date").asText(null);
        Optional<LocalDate> posted = PostedDateLabelParser.parseIsoDate(publishedAt);
        if (PostedDateLabelParser.isOlderThan(posted, cutoff)) return null;

        List<String> locations = new ArrayList<>();
        if (node.path("remoteWork").asBoolean(false)) locations.add(REMOTE);
        for (JsonNode loc : node.path("locations")) {
            String name = loc.path("title").asText("").trim();
            if (!name.isBlank()) locations.add(name);
        }

        Set<String> skills = new LinkedHashSet<>();
        for (JsonNode skill : node.path("skills")) {
            String name = skill.path("title").asText("").trim();
            if (!name.isBlank()) skills.add(name);
        }

        String salary = node.path("salary").path("formatted").asText("").trim();
        String company = node.path("company").path("title").asText("").trim();

        JobPosting job = new JobPosting();
        job.setJobId("habrcareer-" + id);
        job.setTitle(title);
        job.setCompany(company.isBlank() ? null : company);
        job.setLocations(locations.isEmpty() ? List.of(REMOTE) : locations);
        job.setUrl(BASE_URL + node.path("href").asText("/vacancies/" + id));
        job.setSource(getName());
        job.setSalary(salary.isBlank() ? null : salary);
        job.setSkills(skills.isEmpty() ? null : String.join(",", skills));
        job.setPostedAtLabel(publishedAt);
        job.setJobType(JobType.VACANCY);
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }
}

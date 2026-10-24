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
 * Scraper for getmatch.ru — IT-only board (~900 active offers) with a public JSON API
 * {@code /api/offers?pa=all}, newest first. {@code limit}/{@code offset} are appended here;
 * paging stops at {@code meta.total} or once a page has nothing within {@code maxAgeDays}.
 * Specialisation query params don't filter server-side, so PM/design/analyst offers are dropped
 * here via {@link TechRelevance} on the position title.
 */
@Service
public class GetMatchScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(GetMatchScraperService.class);
    private static final String BASE_URL = "https://getmatch.ru";
    private static final String DEFAULT_URL = BASE_URL + "/api/offers?pa=all";
    private static final int PAGE_SIZE = 100;
    private static final int MAX_PAGES = 15;
    private static final String REMOTE = "Remote";
    private static final String REMOTE_FORMAT = "remote";

    private final JobSearcherProperties properties;
    private final ScraperHttpClient http;

    public GetMatchScraperService(JobSearcherProperties properties, ScraperHttpClient http) {
        this.properties = properties;
        this.http = http;
    }

    @Override
    public String getName() { return "GetMatch"; }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getGetmatch();
        if (!config.isEnabled()) return List.of();

        List<String> urls = config.getUrls().isEmpty() ? List.of(DEFAULT_URL) : config.getUrls();
        LocalDate cutoff = config.getMaxAgeDays() > 0 ? LocalDate.now().minusDays(config.getMaxAgeDays()) : null;
        List<JobPosting> result = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();

        for (String url : urls) {
            int parsed = 0;
            for (int page = 0; page < MAX_PAGES; page++) {
                int offset = page * PAGE_SIZE;
                JsonNode body = http.getJson(getName(),
                        url + (url.contains("?") ? "&" : "?") + "limit=" + PAGE_SIZE + "&offset=" + offset);
                if (body == null || !body.path("offers").isArray()) break;

                int fresh = 0;
                for (JsonNode node : body.path("offers")) {
                    JobPosting job = parse(node, cutoff);
                    if (job == null) continue;
                    fresh++;
                    if (seenIds.add(job.getJobId())) {
                        result.add(job);
                        parsed++;
                    }
                }
                if (fresh == 0 || offset + PAGE_SIZE >= body.path("meta").path("total").asInt(0)) break;
            }
            log.info("GetMatch: [{}] → {} jobs", url, parsed);
        }

        log.info("GetMatch: total {} jobs across {} URLs", result.size(), urls.size());
        return result;
    }

    private JobPosting parse(JsonNode node, LocalDate cutoff) {
        String id = node.path("id").asText("");
        String title = node.path("position").asText("").trim();
        if (id.isBlank() || title.isBlank() || !node.path("is_active").asBoolean(true)) return null;
        if (!TechRelevance.matches(title)) return null;

        String publishedAt = node.path("published_at").asText(null);
        Optional<LocalDate> posted = PostedDateLabelParser.parseIsoDate(publishedAt);
        if (PostedDateLabelParser.isOlderThan(posted, cutoff)) return null;

        Set<String> locations = new LinkedHashSet<>();
        for (JsonNode loc : node.path("location_items")) {
            if (loc.path("exclude").asBoolean(false)) continue;
            if (REMOTE_FORMAT.equals(loc.path("format").asText())) locations.add(REMOTE);
            String label = loc.path("label").asText("").trim();
            if (!label.isBlank()) locations.add(label);
        }

        Set<String> skills = new LinkedHashSet<>();
        for (JsonNode skill : node.path("skills_objects")) {
            String name = skill.path("name").asText("").trim();
            if (!name.isBlank()) skills.add(name);
        }

        String company = node.path("company").path("name").asText("").trim();

        JobPosting job = new JobPosting();
        job.setJobId("getmatch-" + id);
        job.setTitle(title);
        job.setCompany(company.isBlank() ? null : company);
        job.setLocations(new ArrayList<>(locations));
        job.setUrl(BASE_URL + node.path("url").asText("/vacancies/" + id));
        job.setSource(getName());
        job.setSalary(formatSalary(node));
        job.setSkills(skills.isEmpty() ? null : String.join(",", skills));
        job.setPostedAtLabel(publishedAt);
        job.setJobType(JobType.VACANCY);
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }

    private static String formatSalary(JsonNode node) {
        if (node.path("salary_hidden").asBoolean(false)) return null;
        JsonNode from = node.path("salary_display_from");
        JsonNode to = node.path("salary_display_to");
        if (from.isNull() && to.isNull()) return null;
        String range = from.isNull() ? to.asText()
                : to.isNull() || from.asLong() == to.asLong() ? from.asText()
                : from.asText() + "-" + to.asText();
        String currency = node.path("salary_currency").asText("");
        return currency.isBlank() ? range : range + " " + currency;
    }
}

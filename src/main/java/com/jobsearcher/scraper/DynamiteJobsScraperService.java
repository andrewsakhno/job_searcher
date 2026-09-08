package com.jobsearcher.scraper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JobType;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Scraper for dynamitejobs.com — a Vue/Pinia SPA with no public JSON API (job data loads
 * client-side from a private backend, confirmed live: initial HTML carries no job data at all).
 * Individual job pages ARE server-rendered with a schema.org {@code JobPosting} JSON-LD block for
 * SEO, so this walks the site's public per-category sitemap (which carries a {@code <lastmod>}
 * per job) for URLs, then fetches and parses the JSON-LD off each job page directly — plain
 * HTTP/Jsoup, no Playwright needed. The configured sitemap URL already scopes to one category
 * (e.g. "development"), so no further client-side relevance filtering is applied.
 */
@Service
public class DynamiteJobsScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(DynamiteJobsScraperService.class);
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final int MAX_JOBS_PER_RUN = 200;

    private final JobSearcherProperties properties;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;

    public DynamiteJobsScraperService(JobSearcherProperties properties,
                                       RestTemplate restTemplate,
                                       ObjectMapper objectMapper) {
        this.properties = properties;
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public String getName() { return "DynamiteJobs"; }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getDynamitejobs();
        if (!config.isEnabled()) return List.of();

        LocalDateTime cutoff = config.getMaxAgeDays() > 0
                ? LocalDateTime.now().minusDays(config.getMaxAgeDays())
                : null;

        List<JobPosting> result = new ArrayList<>();
        for (String sitemapUrl : config.getUrls()) {
            List<String> jobUrls = fetchSitemapJobUrls(sitemapUrl, cutoff);

            int parsed = 0;
            for (String jobUrl : jobUrls) {
                if (result.size() >= MAX_JOBS_PER_RUN) break;
                JobPosting job = fetchJob(jobUrl);
                if (job != null) {
                    result.add(job);
                    parsed++;
                }
            }
            log.info("DynamiteJobs: [{}] → {} jobs ({} URLs in window)", sitemapUrl, parsed, jobUrls.size());
        }

        log.info("DynamiteJobs: total {} jobs", result.size());
        return result;
    }

    private List<String> fetchSitemapJobUrls(String sitemapUrl, LocalDateTime cutoff) {
        String xml = fetchBody(sitemapUrl, "application/xml, text/xml");
        if (xml == null) return List.of();

        List<String> urls = new ArrayList<>();
        try {
            Document doc = Jsoup.parse(xml, "", Parser.xmlParser());
            for (Element urlEl : doc.select("url")) {
                Element locEl = urlEl.selectFirst("loc");
                if (locEl == null) continue;
                String loc = locEl.text().trim();
                if (!loc.contains("/remote-job/")) continue; // skip category/skill index pages in the same sitemap

                if (cutoff != null) {
                    Element lastmodEl = urlEl.selectFirst("lastmod");
                    LocalDateTime lastmod = lastmodEl != null ? parseLastmod(lastmodEl.text().trim()) : null;
                    if (lastmod != null && lastmod.isBefore(cutoff)) continue;
                }
                urls.add(loc);
            }
        } catch (Exception e) {
            log.error("DynamiteJobs: failed to parse sitemap [{}]", sitemapUrl, e);
        }
        return urls;
    }

    private LocalDateTime parseLastmod(String raw) {
        if (raw.isBlank()) return null;
        try {
            return OffsetDateTime.parse(raw, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toLocalDateTime();
        } catch (Exception e) {
            return null;
        }
    }

    private JobPosting fetchJob(String url) {
        String html = fetchBody(url, "text/html");
        if (html == null) return null;

        Document doc = Jsoup.parse(html, url);
        JsonNode ld = JsonLdJobPosting.extract(doc, objectMapper);
        if (ld == null) {
            log.debug("DynamiteJobs: no JobPosting JSON-LD on [{}]", url);
            return null;
        }
        return parseJob(ld, url);
    }

    private JobPosting parseJob(JsonNode ld, String url) {
        String title = ld.path("title").asText(null);
        if (title == null || title.isBlank()) return null;

        String company = ld.path("hiringOrganization").path("name").asText(null);

        List<String> locations = new ArrayList<>();
        locations.add("Remote");
        JsonNode reqs = ld.path("applicantLocationRequirements");
        if (reqs.isArray()) {
            for (JsonNode req : reqs) addLocation(locations, req.path("name").asText(""));
        } else if (reqs.isObject()) {
            addLocation(locations, reqs.path("name").asText(""));
        }

        String descriptionHtml = ld.path("description").asText(null);
        String description = descriptionHtml != null ? Jsoup.parse(descriptionHtml).text() : null;

        String slug = url.replaceFirst("^https?://[^/]+/", "").replaceAll("/$", "");

        JobPosting job = new JobPosting();
        job.setJobId("dynamitejobs-" + slug);
        job.setTitle(title);
        job.setCompany(company);
        job.setLocations(locations);
        job.setUrl(url);
        job.setSource("DynamiteJobs");
        job.setSalary(extractSalary(ld));
        job.setDescription(description);
        job.setJobType(JobType.VACANCY);
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }

    private void addLocation(List<String> locations, String name) {
        String trimmed = name.trim();
        if (!trimmed.isBlank() && !locations.contains(trimmed)) locations.add(trimmed);
    }

    private String extractSalary(JsonNode ld) {
        JsonNode baseSalary = ld.path("baseSalary");
        if (baseSalary.isMissingNode() || baseSalary.isNull()) return null;

        String currency = baseSalary.path("currency").asText("");
        JsonNode value = baseSalary.path("value");
        double min = value.path("minValue").asDouble(0);
        double max = value.path("maxValue").asDouble(0);
        if (min > 0 || max > 0) {
            String range = (min > 0 ? (long) min : (long) max) + "–" + (max > 0 ? (long) max : (long) min);
            return (range + " " + currency).trim();
        }
        double single = value.path("value").asDouble(0);
        return single > 0 ? ((long) single + " " + currency).trim() : null;
    }

    private String fetchBody(String url, String accept) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.set("User-Agent", USER_AGENT);
            headers.set("Accept", accept);

            ResponseEntity<String> resp = restTemplate.exchange(
                    url, HttpMethod.GET, new HttpEntity<>(headers), String.class);

            if (!resp.getStatusCode().is2xxSuccessful() || resp.getBody() == null) {
                log.warn("DynamiteJobs: HTTP {} for [{}]", resp.getStatusCode(), url);
                return null;
            }
            return resp.getBody();

        } catch (Exception e) {
            log.error("DynamiteJobs: failed to fetch [{}]", url, e);
            return null;
        }
    }
}

package com.jobsearcher.scraper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.service.JobFilterService;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

/**
 * Scraper for https://startup.jobs via Algolia search API.
 *
 * Credentials (app-id + api-key) are fetched dynamically from the page's
 * <meta> tags because the search key carries a validUntil timestamp.
 *
 * Config entry (application.yml):
 *   scrapers.startupjobs.enabled: true
 *   scrapers.startupjobs.urls:
 *     - "https://startup.jobs/java-jobs"
 */
@Service
public class StartupJobsScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(StartupJobsScraperService.class);

    private static final String BASE_URL   = "https://startup.jobs";
    private static final String ALGOLIA_URL = "https://%s-dsn.algolia.net/1/indexes/%s/query";
    private static final int    PAGE_SIZE   = 50;
    private static final int    MAX_PAGES   = 10;

    private final JobFilterService filterService;
    private final JobSearcherProperties properties;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;

    public StartupJobsScraperService(JobFilterService filterService,
                                     JobSearcherProperties properties,
                                     RestTemplate restTemplate,
                                     ObjectMapper objectMapper) {
        this.filterService = filterService;
        this.properties    = properties;
        this.restTemplate  = restTemplate;
        this.objectMapper  = objectMapper;
    }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getStartupjobs();
        if (!config.isEnabled()) return List.of();

        List<String> filter = filterService.parse(properties.getSearch().getFilter());
        List<JobPosting> all = new ArrayList<>();

        for (String pageUrl : config.getUrls()) {
            all.addAll(scrapeUrl(pageUrl, filter));
        }
        return all;
    }

    private List<JobPosting> scrapeUrl(String pageUrl, List<String> filter) {
        // 1. Fetch page to get Algolia credentials (key has validUntil — must refresh each run)
        AlgoliaCredentials creds = fetchCredentials(pageUrl);
        if (creds == null) return List.of();

        // 2. Derive Algolia query from URL path  e.g. /java-jobs → "java"
        String query = extractQuery(pageUrl);
        log.info("Startup.jobs: querying Algolia index '{}' for '{}'", creds.index, query);

        // 3. Paginate through results
        List<JobPosting> result = new ArrayList<>();
        int page = 0;

        while (page < MAX_PAGES) {
            JsonNode hits = queryAlgolia(creds, query, page);
            if (hits == null || !hits.isArray() || hits.size() == 0) break;

            for (JsonNode hit : hits) {
                JobPosting job = parseHit(hit);
                if (job == null) continue;

                String searchText = job.getTitle()
                        + " " + job.getCompany()
                        + " " + job.getLocation()
                        + " " + (job.getSkills() != null ? job.getSkills() : "");

                if (filterService.matches(searchText, filter)) {
                    result.add(job);
                }
            }

            // Algolia returns nbPages in the same response; we already have hits so just check size
            if (hits.size() < PAGE_SIZE) break;
            page++;
        }

        log.info("Startup.jobs [{}]: {} jobs passed filter", query, result.size());
        return result;
    }

    // ── step 1: fetch Algolia credentials from page meta tags ─────────────────

    private AlgoliaCredentials fetchCredentials(String pageUrl) {
        try {
            Document doc = Jsoup.connect(pageUrl)
                    .userAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .header("Accept-Encoding", "gzip, deflate, br")
                    .header("Connection", "keep-alive")
                    .header("Upgrade-Insecure-Requests", "1")
                    .header("Sec-Fetch-Dest", "document")
                    .header("Sec-Fetch-Mode", "navigate")
                    .header("Sec-Fetch-Site", "none")
                    .header("Sec-Fetch-User", "?1")
                    .timeout(30_000)
                    .get();

            String appId  = metaContent(doc, "algolia-application-id");
            String apiKey = metaContent(doc, "algolia-api-key-search");
            String index  = metaContent(doc, "algolia-index-post");

            if (appId == null || apiKey == null || index == null) {
                log.error("Startup.jobs: Algolia meta tags not found on [{}]", pageUrl);
                return null;
            }
            return new AlgoliaCredentials(appId, apiKey, index);

        } catch (Exception e) {
            log.error("Startup.jobs: failed to fetch credentials from [{}]: {}", pageUrl, e.getMessage());
            return null;
        }
    }

    private static String metaContent(Document doc, String name) {
        Element el = doc.selectFirst("meta[name=" + name + "]");
        return el != null ? el.attr("content") : null;
    }

    // ── step 2: query Algolia ─────────────────────────────────────────────────

    private JsonNode queryAlgolia(AlgoliaCredentials creds, String query, int page) {
        try {
            String url = String.format(ALGOLIA_URL, creds.appId, creds.index);

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.set("X-Algolia-Application-Id", creds.appId);
            headers.set("X-Algolia-API-Key", creds.apiKey);

            String body = objectMapper.writeValueAsString(new AlgoliaQuery(query, PAGE_SIZE, page));

            ResponseEntity<String> resp = restTemplate.exchange(
                    url, HttpMethod.POST, new HttpEntity<>(body, headers), String.class);

            if (!resp.getStatusCode().is2xxSuccessful() || resp.getBody() == null) {
                log.warn("Startup.jobs: Algolia returned HTTP {} (page {})", resp.getStatusCode(), page);
                return null;
            }

            return objectMapper.readTree(resp.getBody()).path("hits");

        } catch (Exception e) {
            log.error("Startup.jobs: Algolia query failed (page {}): {}", page, e.getMessage());
            return null;
        }
    }

    // ── step 3: parse a hit ───────────────────────────────────────────────────

    private JobPosting parseHit(JsonNode hit) {
        String objectId = hit.path("objectID").asText(null);
        String title    = hit.path("title").asText(null);
        if (objectId == null || title == null || title.isBlank()) return null;

        String company = hit.path("company_name").asText(null);

        // path is the relative URL, e.g. "/java-developer-acme-7966912"
        String path = hit.path("path").asText(null);
        String url  = path != null ? BASE_URL + path : BASE_URL;

        // location
        String location = buildLocation(hit);

        // salary
        String salary = buildSalary(hit);

        // skills: _tags contains technology/role tags like ["Developer","Java","Spring"]
        JsonNode tags = hit.path("_tags");
        String skills = null;
        if (tags.isArray() && tags.size() > 0) {
            skills = StreamSupport.stream(tags.spliterator(), false)
                    .map(t -> t.asText("").trim())
                    .filter(s -> !s.isBlank())
                    .collect(Collectors.joining(", "));
        }

        JobPosting job = new JobPosting();
        job.setJobId("startupjobs-" + objectId);
        job.setTitle(title);
        job.setCompany(company);
        job.setLocation(location);
        job.setUrl(url);
        job.setSource("Startup.jobs");
        job.setSalary(salary);
        job.setSkills(skills);
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }

    private String buildLocation(JsonNode hit) {
        String workplaceType = hit.path("workplace_type_id").asText("");
        if ("remote".equalsIgnoreCase(workplaceType)) return "Remote";

        String location = hit.path("location").asText("").trim();
        if (!location.isBlank()) return "hybrid".equalsIgnoreCase(workplaceType)
                ? location + " (hybrid)" : location;

        // fallback: assemble from city + country
        String city    = hit.path("city").asText("").trim();
        String country = hit.path("country").asText("").trim();
        if (!city.isBlank() && !country.isBlank()) return city + ", " + country;
        if (!city.isBlank()) return city;
        if (!country.isBlank()) return country;
        return null;
    }

    private String buildSalary(JsonNode hit) {
        if (!hit.path("has_salary").asBoolean(false)) return null;

        int min  = hit.path("salary_min").asInt(0);
        int max  = hit.path("salary_max").asInt(0);
        String cur      = hit.path("salary_currency").asText("USD");
        String interval = hit.path("salary_interval").asText("year");

        if (min == 0 && max == 0) return null;

        String salary = min + "–" + max + " " + cur;
        if (!"year".equalsIgnoreCase(interval)) salary += "/" + interval.toLowerCase();
        return salary;
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    /**
     * Extracts a search query from a startup.jobs category URL.
     * Examples:
     *   https://startup.jobs/java-jobs            → "java"
     *   https://startup.jobs/java-spring-jobs     → "java spring"
     *   https://startup.jobs/backend-developer-jobs → "backend developer"
     */
    static String extractQuery(String pageUrl) {
        String path = pageUrl.replaceFirst("https?://startup\\.jobs", "");
        path = path.replaceAll("^/", "").replaceAll("-jobs$", "").replace("-", " ").trim();
        return path.isBlank() ? "java" : path;
    }

    // ── inner types ───────────────────────────────────────────────────────────

    private record AlgoliaCredentials(String appId, String apiKey, String index) {}

    @SuppressWarnings("unused")
    private static final class AlgoliaQuery {
        public final String query;
        public final int    hitsPerPage;
        public final int    page;

        AlgoliaQuery(String query, int hitsPerPage, int page) {
            this.query       = query;
            this.hitsPerPage = hitsPerPage;
            this.page        = page;
        }
    }
}

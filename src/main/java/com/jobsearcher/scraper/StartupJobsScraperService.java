package com.jobsearcher.scraper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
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
import java.util.Optional;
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

    private final JobSearcherProperties properties;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;

    public StartupJobsScraperService(JobSearcherProperties properties,
                                     RestTemplate restTemplate,
                                     ObjectMapper objectMapper) {
        this.properties    = properties;
        this.restTemplate  = restTemplate;
        this.objectMapper  = objectMapper;
    }

    @Override
    public String getName() {
        return "Startup.jobs";
    }

    /**
     * Pinned to the pre-existing value: the default derivation of {@link #getKey()} from
     * {@link #getName()} would produce "startup_jobs" (the "." becomes "_"), which would orphan
     * the already-existing {@code staging_jobs_startupjobs} table and create a second one.
     */
    @Override
    public String getKey() {
        return "startupjobs";
    }

    @Override
    public boolean isRefreshAvailable() {
        return true;
    }

    /**
     * Detail pages embed a standard schema.org {@code JobPosting} JSON-LD block with the full
     * HTML description — far more reliable than scraping the rendered DOM (which is deeply
     * nested/empty-div-heavy from the page's JS framework).
     */
    @Override
    public Optional<JobPosting> fetchSingleJob(String jobId, String url) {
        try {
            Document doc = Jsoup.connect(url)
                    .userAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                    .timeout(30_000)
                    .get();

            JsonNode jobPosting = findJobPostingLd(doc);
            if (jobPosting == null) {
                log.warn("Startup.jobs: fetchSingleJob {} — no JobPosting JSON-LD found: {}", jobId, url);
                return Optional.empty();
            }

            Element h1 = doc.selectFirst("h1");
            String title = h1 != null ? h1.text().trim() : jobPosting.path("title").asText(null);
            if (title == null || title.isEmpty()) {
                log.warn("Startup.jobs: fetchSingleJob {} — no title found", jobId);
                return Optional.empty();
            }

            String company = jobPosting.path("hiringOrganization").path("name").asText(null);
            String description = jobPosting.path("description").asText(null);
            List<String> locations = buildLocationsFromLd(jobPosting);
            String salary = buildSalaryFromLd(jobPosting);

            JobPosting job = new JobPosting();
            job.setJobId(jobId);
            job.setTitle(title);
            job.setCompany(company);
            job.setLocations(locations);
            job.setUrl(url);
            job.setSource("Startup.jobs");
            job.setSalary(salary);
            job.setDescription(description);
            return Optional.of(job);

        } catch (Exception e) {
            log.warn("Startup.jobs: fetchSingleJob {} — fetch failed: {}", jobId, e.getMessage());
            return Optional.empty();
        }
    }

    /** Finds the {@code JobPosting} object among the page's (possibly several/array-wrapped) JSON-LD script tags. */
    private JsonNode findJobPostingLd(Document doc) {
        for (Element script : doc.select("script[type=application/ld+json]")) {
            try {
                JsonNode root = objectMapper.readTree(script.data());
                if (root.isArray()) {
                    for (JsonNode node : root) {
                        if ("JobPosting".equals(node.path("@type").asText())) return node;
                    }
                } else if ("JobPosting".equals(root.path("@type").asText())) {
                    return root;
                }
            } catch (Exception ignored) {
                // not valid/relevant JSON-LD — try the next script tag
            }
        }
        return null;
    }

    private List<String> buildLocationsFromLd(JsonNode jobPosting) {
        if ("TELECOMMUTE".equalsIgnoreCase(jobPosting.path("jobLocationType").asText(""))) {
            return List.of("Remote");
        }
        JsonNode address = jobPosting.path("jobLocation").path("address");
        String city    = address.path("addressLocality").asText("").trim();
        String country = address.path("addressCountry").asText("").trim();
        if (!city.isBlank() && !country.isBlank()) return List.of(city, country);
        if (!city.isBlank()) return List.of(city);
        if (!country.isBlank()) return List.of(country);
        return List.of();
    }

    private String buildSalaryFromLd(JsonNode jobPosting) {
        JsonNode baseSalary = jobPosting.path("baseSalary");
        if (!baseSalary.isObject()) return null;
        JsonNode value = baseSalary.path("value");
        int min = value.path("minValue").asInt(0);
        int max = value.path("maxValue").asInt(0);
        if (min == 0 && max == 0) return null;
        String cur  = baseSalary.path("currency").asText("USD");
        String unit = value.path("unitText").asText("YEAR");
        String salary = min + "–" + max + " " + cur;
        if (!"YEAR".equalsIgnoreCase(unit)) salary += "/" + unit.toLowerCase();
        return salary;
    }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getStartupjobs();
        if (!config.isEnabled()) return List.of();

        List<JobPosting> all = new ArrayList<>();

        for (String pageUrl : config.getUrls()) {
            all.addAll(scrapeUrl(pageUrl));
        }
        return all;
    }

    private List<JobPosting> scrapeUrl(String pageUrl) {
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
            if (hits == null || !hits.isArray() || hits.isEmpty()) break;

            int batchSize = hits.size();
            int batchParsed = 0;
            for (JsonNode hit : hits) {
                JobPosting job = parseHit(hit);
                if (job != null) {
                    result.add(job);
                    batchParsed++;
                }
            }
            if (batchParsed < batchSize) {
                log.warn("Startup.jobs: page {} — parsed {}/{} hits (skipped {})",
                        page, batchParsed, batchSize, batchSize - batchParsed);
            }

            // Algolia returns nbPages in the same response; we already have hits so just check size
            if (hits.size() < PAGE_SIZE) break;
            page++;
        }

        log.info("Startup.jobs [{}]: {} jobs", query, result.size());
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
            log.error("Startup.jobs: failed to fetch credentials from [{}]", pageUrl, e);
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
            log.error("Startup.jobs: Algolia query failed (page {})", page, e);
            return null;
        }
    }

    // ── step 3: parse a hit ───────────────────────────────────────────────────

    private JobPosting parseHit(JsonNode hit) {
        String objectId = hit.path("objectID").asText(null);
        String title    = hit.path("title").asText(null);
        if (objectId == null || title == null || title.isBlank()) {
            log.debug("Startup.jobs: skipping hit — missing objectId/title (objectId={}, title={})", objectId, title);
            return null;
        }

        String company = hit.path("company_name").asText(null);

        // path is the relative URL, e.g. "/java-developer-acme-7966912"
        String path = hit.path("path").asText(null);
        String url  = path != null ? BASE_URL + path : BASE_URL;

        // location
        List<String> locations = buildLocations(hit);

        // salary
        String salary = buildSalary(hit);

        // skills: _tags contains technology/role tags like ["Developer","Java","Spring"]
        JsonNode tags = hit.path("_tags");
        String skills = null;
        if (tags.isArray() && !tags.isEmpty()) {
            skills = StreamSupport.stream(tags.spliterator(), false)
                    .map(t -> t.asText("").trim())
                    .filter(s -> !s.isBlank())
                    .collect(Collectors.joining(", "));
        }

        JobPosting job = new JobPosting();
        job.setJobId("startupjobs-" + objectId);
        job.setTitle(title);
        job.setCompany(company);
        job.setLocations(locations);
        job.setUrl(url);
        job.setSource("Startup.jobs");
        job.setSalary(salary);
        job.setSkills(skills);
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }

    private List<String> buildLocations(JsonNode hit) {
        String workplaceType = hit.path("workplace_type_id").asText("");
        if ("remote".equalsIgnoreCase(workplaceType)) return List.of("Remote");

        String location = hit.path("location").asText("").trim();
        if (!location.isBlank()) {
            String loc = "hybrid".equalsIgnoreCase(workplaceType) ? location + " (hybrid)" : location;
            return List.of(loc);
        }

        // fallback: assemble from city + country
        String city    = hit.path("city").asText("").trim();
        String country = hit.path("country").asText("").trim();
        if (!city.isBlank() && !country.isBlank()) return List.of(city, country);
        if (!city.isBlank()) return List.of(city);
        if (!country.isBlank()) return List.of(country);
        return List.of();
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

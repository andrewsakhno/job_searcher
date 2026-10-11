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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Scraper for flexa.careers — a React SPA with no public JSON API on its search page (confirmed
 * live: the search page's initial HTML carries no job data, and no {@code /api/...} route is
 * reachable directly). Individual job pages ARE server-rendered with a schema.org
 * {@code JobPosting} JSON-LD block for SEO, so this reads job URLs straight out of the site's
 * main {@code sitemap.xml} (13k+ entries, newest-first, mixed across every discipline the site's
 * client companies hire for — not just software) and fetches+parses the JSON-LD off each one
 * directly — plain HTTP/Jsoup, no Playwright needed. Since the sitemap carries no category or
 * lastmod up front, a broad {@link TechRelevance} match against the URL slug itself (with a small
 * exclusion list for non-software fields that also use the word "engineer") keeps the per-run
 * page-fetch volume bounded to plausible tech roles without narrowing to a literal keyword.
 */
@Service
public class FlexaScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(FlexaScraperService.class);
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final int MAX_JOBS_PER_RUN = 150;

    // Non-software disciplines that also use "engineer"/"technician" in their titles, e.g.
    // "baesystems-facilities-mechanical-engineer" or "bt-advanced-network-technician".
    private static final Set<String> EXCLUDE_TERMS = Set.of(
            "mechanical", "electrical", "civil-engineer", "facilities", "hvac", "plumbing",
            "network-technician", "field-technician", "process-engineer", "structural");

    private final JobSearcherProperties properties;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;

    public FlexaScraperService(JobSearcherProperties properties,
                                RestTemplate restTemplate,
                                ObjectMapper objectMapper) {
        this.properties = properties;
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public String getName() { return "Flexa"; }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getFlexa();
        if (!config.isEnabled()) return List.of();

        List<JobPosting> result = new ArrayList<>();
        for (String sitemapUrl : config.getUrls()) {
            List<String> jobUrls = fetchRelevantJobUrls(sitemapUrl);

            int parsed = 0;
            for (String jobUrl : jobUrls) {
                if (result.size() >= MAX_JOBS_PER_RUN) break;
                JobPosting job = fetchJob(jobUrl);
                if (job != null) {
                    result.add(job);
                    parsed++;
                }
            }
            log.info("Flexa: [{}] → {} jobs ({} candidate URLs)", sitemapUrl, parsed, jobUrls.size());
        }

        log.info("Flexa: total {} jobs", result.size());
        return result;
    }

    private List<String> fetchRelevantJobUrls(String sitemapUrl) {
        String xml = fetchBody(sitemapUrl, "application/xml, text/xml");
        if (xml == null) return List.of();

        List<String> urls = new ArrayList<>();
        try {
            Document doc = Jsoup.parse(xml, "", Parser.xmlParser());
            for (Element urlEl : doc.select("url")) {
                Element locEl = urlEl.selectFirst("loc");
                if (locEl == null) continue;
                String loc = locEl.text().trim();
                if (!loc.contains("/jobs/")) continue; // skip non-job pages (/companies/..., /jobs root, ...)

                String slug = loc.substring(loc.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
                if (slug.isBlank()) continue;
                if (isExcluded(slug)) continue;
                if (!TechRelevance.matches(slug)) continue;

                urls.add(loc);
            }
        } catch (Exception e) {
            log.error("Flexa: failed to parse sitemap [{}]", sitemapUrl, e);
        }
        return urls;
    }

    private boolean isExcluded(String slug) {
        for (String term : EXCLUDE_TERMS) {
            if (slug.contains(term)) return true;
        }
        return false;
    }

    private JobPosting fetchJob(String url) {
        String html = fetchBody(url, "text/html");
        if (html == null) return null;

        Document doc = Jsoup.parse(html, url);
        JsonNode ld = JsonLdJobPosting.extract(doc, objectMapper);
        if (ld == null) {
            log.debug("Flexa: no JobPosting JSON-LD on [{}]", url);
            return null;
        }
        return parseJob(ld, url);
    }

    private JobPosting parseJob(JsonNode ld, String url) {
        String title = ld.path("title").asText(null);
        if (title == null || title.isBlank()) return null;

        String company = ld.path("hiringOrganization").path("name").asText(null);

        List<String> locations = new ArrayList<>();
        JsonNode jobLocation = ld.path("jobLocation");
        if (jobLocation.isArray()) {
            for (JsonNode place : jobLocation) {
                addAddressLocation(locations, place.path("address"));
            }
        } else {
            addAddressLocation(locations, jobLocation.path("address"));
        }
        if (locations.isEmpty()) locations.add("Remote");

        String descriptionHtml = ld.path("description").asText(null);
        String description = descriptionHtml != null ? Jsoup.parse(descriptionHtml).text() : null;

        String slug = url.replaceFirst("^https?://[^/]+/jobs/", "");

        JobPosting job = new JobPosting();
        job.setJobId("flexa-" + slug);
        job.setTitle(title);
        job.setCompany(company);
        job.setLocations(locations);
        job.setUrl(url);
        job.setSource("Flexa");
        job.setSalary(extractSalary(ld));
        job.setDescription(description);
        job.setJobType(JobType.VACANCY);
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }

    private void addAddressLocation(List<String> locations, JsonNode address) {
        if (address.isTextual()) {
            addLocation(locations, address.asText(""));
            return;
        }
        addLocation(locations, address.path("addressLocality").asText(""));
        addLocation(locations, address.path("addressRegion").asText(""));
        addLocation(locations, address.path("addressCountry").asText(""));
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
                log.warn("Flexa: HTTP {} for [{}]", resp.getStatusCode(), url);
                return null;
            }
            return resp.getBody();

        } catch (Exception e) {
            log.error("Flexa: failed to fetch [{}]", url, e);
            return null;
        }
    }
}

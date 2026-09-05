package com.jobsearcher.scraper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.service.LocationNormalizationService;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Scraper for https://solid.jobs — Polish IT job board with 100% transparent salaries.
 *
 * Fetches the Angular SSR page (e.g. /offers/it or /praca/java-developer), parses the
 * Angular ng-state transfer state, and extracts the embedded offers list.
 *
 * Config entry (application.yml):
 *   scrapers.solidjobs.enabled: true
 *   scrapers.solidjobs.urls:
 *     - "https://solid.jobs/praca/java-developer"
 */
@Service
public class SolidJobsScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(SolidJobsScraperService.class);

    private static final String BASE_URL   = "https://solid.jobs";
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final int TIMEOUT_MS = 30_000;

    private final JobSearcherProperties properties;
    private final ObjectMapper objectMapper;
    private final LocationNormalizationService locationNormalizationService;

    public SolidJobsScraperService(JobSearcherProperties properties,
                                   ObjectMapper objectMapper,
                                   LocationNormalizationService locationNormalizationService) {
        this.properties                 = properties;
        this.objectMapper               = objectMapper;
        this.locationNormalizationService = locationNormalizationService;
    }

    @Override
    public boolean isRefreshAvailable() {
        return true;
    }

    @Override
    public Optional<JobPosting> fetchSingleJob(String jobId, String url) {
        try {
            Document doc = Jsoup.connect(url)
                    .userAgent(USER_AGENT)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "pl-PL,pl;q=0.9,en-US;q=0.8,en;q=0.7")
                    .maxBodySize(0)
                    .timeout(TIMEOUT_MS)
                    .get();

            Element ngStateEl = doc.getElementById("ng-state");
            if (ngStateEl == null) {
                log.warn("SolidJobs refresh: no ng-state on [{}]", url);
                return Optional.empty();
            }

            JsonNode root = objectMapper.readTree(ngStateEl.data());
            JsonNode offerNode = findSingleOfferNode(root);
            if (offerNode == null) {
                log.warn("SolidJobs refresh: jobOfferDetails not found on [{}]", url);
                return Optional.empty();
            }

            return Optional.ofNullable(parseOffer(offerNode));
        } catch (Exception e) {
            log.error("SolidJobs refresh: failed to fetch [{}]", url, e);
            return Optional.empty();
        }
    }

    /**
     * Finds the single-offer node on /offer/{id}/{slug} pages.
     * Those pages embed: { b: { isFound, isExpired, jobOfferDetails: { jobTitle, ... } } }
     */
    private JsonNode findSingleOfferNode(JsonNode root) {
        Iterator<Map.Entry<String, JsonNode>> fields = root.fields();
        while (fields.hasNext()) {
            JsonNode v = fields.next().getValue();
            if (!v.isObject()) continue;
            JsonNode b = v.path("b");
            if (b.isObject() && b.has("jobOfferDetails") && b.path("jobOfferDetails").has("jobTitle")) {
                return b.path("jobOfferDetails");
            }
        }
        return null;
    }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getSolidjobs();
        if (!config.isEnabled()) return List.of();

        List<JobPosting> result = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();

        for (String url : config.getUrls()) {
            result.addAll(fetchFromPage(url, seenKeys));
        }

        log.info("SolidJobs: total {} jobs across {} URLs", result.size(), config.getUrls().size());
        return result;
    }

    private List<JobPosting> fetchFromPage(String pageUrl, Set<String> seenKeys) {
        try {
            Document doc = Jsoup.connect(pageUrl)
                    .userAgent(USER_AGENT)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "pl-PL,pl;q=0.9,en-US;q=0.8,en;q=0.7")
                    .maxBodySize(0)
                    .timeout(TIMEOUT_MS)
                    .get();

            Element ngStateEl = doc.getElementById("ng-state");
            if (ngStateEl == null) {
                log.warn("SolidJobs: no ng-state script found on [{}]", pageUrl);
                return List.of();
            }

            JsonNode root = objectMapper.readTree(ngStateEl.data());
            JsonNode offersArray = findOffersArray(root);

            if (offersArray == null || !offersArray.isArray() || offersArray.isEmpty()) {
                log.warn("SolidJobs: no offers array in ng-state for [{}]", pageUrl);
                return List.of();
            }

            List<JobPosting> jobs = new ArrayList<>();
            for (JsonNode node : offersArray) {
                String key = node.path("jobOfferKey").asText(null);
                if (key == null || seenKeys.contains(key)) continue;
                seenKeys.add(key);

                JobPosting job = parseOffer(node);
                if (job != null) jobs.add(job);
            }

            log.info("SolidJobs: [{}] → {} jobs", pageUrl, jobs.size());
            return jobs;

        } catch (Exception e) {
            log.error("SolidJobs: failed to fetch [{}]", pageUrl, e);
            return List.of();
        }
    }

    /**
     * Locates the offers array inside the Angular ng-state JSON.
     *
     * Two page layouts are handled:
     * - /offers/{division}: top-level cache entry whose body (b) is a direct array of offer objects
     * - /praca/{slug}: top-level cache entry whose body (b) is an object with an "offers" sub-array
     */
    private JsonNode findOffersArray(JsonNode root) {
        Iterator<Map.Entry<String, JsonNode>> fields = root.fields();
        while (fields.hasNext()) {
            JsonNode v = fields.next().getValue();
            if (!v.isObject()) continue;

            JsonNode b = v.path("b");
            if (b.isArray() && !b.isEmpty() && b.get(0).has("jobTitle")) {
                return b;
            }
            if (b.isObject() && b.path("offers").isArray() && !b.path("offers").isEmpty()) {
                return b.path("offers");
            }
        }
        return null;
    }

    private JobPosting parseOffer(JsonNode node) {
        String key   = node.path("jobOfferKey").asText(null);
        String title = node.path("jobTitle").asText(null);
        if (key == null || title == null || title.isBlank()) {
            log.debug("SolidJobs: skipping offer — missing key/title");
            return null;
        }

        long   numericId   = node.path("id").asLong(0);
        String jobOfferUrl = node.path("jobOfferUrl").asText("");
        String url         = BASE_URL + "/offer/" + numericId + "/" + jobOfferUrl;

        String company = node.path("companyName").asText(null);
        String salary  = parseSalary(node.path("salaryRange"));

        List<String> locations = parseLocations(node);
        List<String> skillList = parseSkills(node);
        String skills = skillList.isEmpty() ? null : String.join(", ", skillList);

        JobPosting job = new JobPosting();
        job.setJobId("solidjobs-" + key);
        job.setTitle(title);
        job.setCompany(company);
        job.setLocations(locations);
        job.setUrl(url);
        job.setSource("SolidJobs");
        job.setSalary(salary);
        job.setSkills(skills);
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }

    private List<String> parseLocations(JsonNode node) {
        String remote = node.path("remotePossible").asText("").trim();
        String city   = node.path("companyCity").asText("").trim();

        if (!remote.isBlank()) {
            Optional<String> canonical = locationNormalizationService.normalize(remote);
            if (canonical.isPresent()) {
                String key = canonical.get();
                // Fully-remote: no office city needed; any other mode (e.g. Hybrid): include city
                if ("Remote".equals(key)) return List.of("Remote");
                return city.isBlank() ? List.of(key) : List.of(key, city);
            }
            // Unknown work-mode value — tracked by LocationNormalizationService; fall through to city
        }

        if (!city.isBlank()) {
            return List.of(city);
        }
        // Fall back to last segment of the address string (e.g. "Towarowa 28, Warszawa" → "Warszawa")
        String address = node.path("companyAddress").asText("").trim();
        if (!address.isBlank()) {
            String[] parts = address.split(",");
            String last = parts[parts.length - 1].trim();
            if (!last.isBlank()) return List.of(last);
        }
        return List.of();
    }

    private String parseSalary(JsonNode sr) {
        if (sr.isMissingNode() || sr.isNull()) return null;

        double lower = sr.path("lowerBound").asDouble(0);
        double upper = sr.path("upperBound").asDouble(0);
        if (lower == 0 && upper == 0) return null;

        String currency = sr.path("currency").asText("PLN");
        String type     = sr.path("employmentType").asText("");
        String period   = sr.path("salaryPeriod").asText("");

        String periodSuffix = switch (period) {
            case "Month" -> "/mies.";
            case "Year"  -> "/rok";
            case "Hour"  -> "/h";
            default      -> "";
        };
        String typeSuffix = type.isBlank() ? "" : " (" + type + ")";

        return String.format("%.0f–%.0f %s%s%s", lower, upper, currency, periodSuffix, typeSuffix);
    }

    private List<String> parseSkills(JsonNode node) {
        List<String> skills = new ArrayList<>();
        JsonNode arr = node.path("requiredSkills");
        if (!arr.isArray()) return skills;

        for (JsonNode s : arr) {
            String name  = s.path("name").asText("").trim();
            String level = s.path("skillLevel").asText("").trim();
            if (name.isBlank()) continue;
            skills.add("NiceToHave".equals(level) ? name + ":nth" : name);
        }
        return skills;
    }
}

package com.jobsearcher.scraper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.Skill;
import com.jobsearcher.service.SkillCanonicalizationService;
import org.jsoup.Jsoup;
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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Scraper for https://www.olx.pl/praca — Poland's classifieds site, "Praca" (jobs) category
 * (category_id=4). No login/Cloudflare challenge; the site's own public REST API
 * ({@code https://www.olx.pl/api/v1/offers}) is the same one the SSR page hydrates its
 * {@code window.__PRERENDERED_STATE__} blob from, so this scraper hits it directly instead of
 * scraping HTML. Each offer already carries its full HTML description, salary and location in the
 * listing response — no separate detail-page fetch is needed for {@link #fetchJobs()}; the single-
 * offer endpoint ({@code /api/v1/offers/{id}}) is only used by {@link #fetchSingleJob} for refresh.
 *
 * <p>Pagination is {@code offset}/{@code limit} (max observed {@code limit=40}); the API caps
 * {@code metadata.total_elements} at 1000 regardless of the true result count
 * ({@code metadata.visible_total_count} can be far higher), so at most ~25 pages ever exist for a
 * given query — {@link #fetchAllPages} stops as soon as a page comes back empty or fully
 * duplicate. Each page also injects a handful of promoted offers on top of the requested
 * {@code limit} (see {@code metadata.promoted}), which can repeat across pages — deduplicated via
 * {@code seenIds} like every other paginating scraper here.
 *
 * Config entry (application.yml):
 *   scrapers.olx.enabled: true
 *   scrapers.olx.urls:
 *     - "https://www.olx.pl/api/v1/offers?category_id=4"
 */
@Service
public class OlxScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(OlxScraperService.class);

    private static final String DEFAULT_API_URL = "https://www.olx.pl/api/v1/offers?category_id=4";
    private static final String SINGLE_OFFER_API_URL = "https://www.olx.pl/api/v1/offers/";
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final int RESULTS_PER_PAGE = 40;
    private static final int MAX_PAGES = 30;
    private static final String JOB_ID_PREFIX = "olx-";

    private final JobSearcherProperties properties;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final SkillCanonicalizationService skillCanonicalizationService;

    public OlxScraperService(JobSearcherProperties properties, RestTemplate restTemplate, ObjectMapper objectMapper,
                              SkillCanonicalizationService skillCanonicalizationService) {
        this.properties = properties;
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
        this.skillCanonicalizationService = skillCanonicalizationService;
    }

    @Override
    public String getName() {
        return "OLX.pl";
    }

    @Override
    public boolean isRefreshAvailable() {
        return true;
    }

    @Override
    public boolean supportsUrl(String url) {
        return url != null && url.contains("olx.pl") && url.contains("/oferta/");
    }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getOlx();
        if (!config.isEnabled()) return List.of();

        List<String> baseUrls = config.getUrls().isEmpty() ? List.of(DEFAULT_API_URL) : config.getUrls();

        List<JobPosting> all = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        for (String baseUrl : baseUrls) {
            for (JobPosting job : fetchAllPages(baseUrl)) {
                if (seenIds.add(job.getJobId())) all.add(job);
            }
        }
        log.info("OLX.pl: {} jobs total", all.size());
        return all;
    }

    @Override
    public Optional<JobPosting> fetchSingleJob(String jobId, String url) {
        String id = jobId != null && jobId.startsWith(JOB_ID_PREFIX)
                ? jobId.substring(JOB_ID_PREFIX.length())
                : null;
        if (id == null) {
            log.warn("OLX.pl: fetchSingleJob {} — jobId has no numeric offer id", jobId);
            return Optional.empty();
        }

        JsonNode body = fetchJson(SINGLE_OFFER_API_URL + id);
        JsonNode offer = body == null ? null : body.path("data");
        if (offer == null || offer.isMissingNode()) {
            log.warn("OLX.pl: fetchSingleJob {} — no offer data", jobId);
            return Optional.empty();
        }

        JobPosting job = parseOffer(offer, skillCanonicalizationService.loadSkillCache());
        return Optional.ofNullable(job);
    }

    // ── listing pages ───────────────────────────────────────────────────────

    private List<JobPosting> fetchAllPages(String baseUrl) {
        List<JobPosting> all = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        Map<String, Skill> skillCache = skillCanonicalizationService.loadSkillCache();
        int pageCount = 1;

        for (int page = 0; page < Math.min(pageCount, MAX_PAGES); page++) {
            int offset = page * RESULTS_PER_PAGE;
            String separator = baseUrl.contains("?") ? "&" : "?";
            String url = baseUrl + separator + "offset=" + offset + "&limit=" + RESULTS_PER_PAGE;
            JsonNode body = fetchJson(url);
            if (body == null) break;

            JsonNode data = body.path("data");
            if (!data.isArray() || data.isEmpty()) break;

            if (page == 0) {
                int totalElements = body.path("metadata").path("total_elements").asInt(0);
                pageCount = Math.max(1, (int) Math.ceil(totalElements / (double) RESULTS_PER_PAGE));
            }

            boolean anyNew = false;
            for (JsonNode offer : data) {
                JobPosting job = parseOffer(offer, skillCache);
                if (job != null && seenIds.add(job.getJobId())) {
                    all.add(job);
                    anyNew = true;
                }
            }
            if (!anyNew) break;
        }
        return all;
    }

    private JsonNode fetchJson(String url) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.set("User-Agent", USER_AGENT);
            headers.set("Accept", "application/json");
            headers.set("Accept-Language", "pl-PL,pl;q=0.9");

            ResponseEntity<String> resp = restTemplate.exchange(
                    url, HttpMethod.GET, new HttpEntity<>(headers), String.class);

            if (!resp.getStatusCode().is2xxSuccessful() || resp.getBody() == null) {
                log.warn("OLX.pl: HTTP {} for [{}]", resp.getStatusCode(), url);
                return null;
            }
            return objectMapper.readTree(resp.getBody());
        } catch (Exception e) {
            log.warn("OLX.pl: fetch failed [{}]: {}", url, e.getMessage());
            return null;
        }
    }

    // ── offer parsing ───────────────────────────────────────────────────────

    private JobPosting parseOffer(JsonNode offer, Map<String, Skill> skillCache) {
        long id = offer.path("id").asLong(0);
        String title = offer.path("title").asText("").trim();
        String url = offer.path("url").asText("").trim();
        if (id == 0 || title.isEmpty() || url.isEmpty()) return null;

        String description = extractDescription(offer.path("description").asText(""));

        JobPosting job = new JobPosting();
        job.setJobId(JOB_ID_PREFIX + id);
        job.setTitle(title);
        job.setCompany(extractCompany(offer.path("user")));
        job.setLocations(extractLocations(offer));
        job.setUrl(url);
        job.setSource(getName());
        job.setSalary(extractSalary(offer.path("params")));
        job.setDescription(description);
        job.setSkills(extractSkills(title, description, skillCache));
        job.setPostedAtLabel(formatPostedAt(offer.path("created_time").asText(null)));
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }

    /** OLX's API carries no structured skill/requirement list (unlike FreeHire/NoFluffJobs/JustJoinIt) —
     *  the only skill signal is the free-text title + description, so known vocabulary names are
     *  matched against it the same way a manually pasted vacancy description is (see {@code
     *  VectorMatchService#matchManualSkills}), via {@link SkillCanonicalizationService#matchKnownSkills}'s
     *  word-boundary n-gram matching. Without this, every OLX vacancy has zero {@code skillEntities} and
     *  the vector-match ("V") pill always 400s with "no structured skill tags to match against". */
    private String extractSkills(String title, String description, Map<String, Skill> skillCache) {
        List<String> matched = skillCanonicalizationService.matchKnownSkills(
                List.of(title, description == null ? "" : description), skillCache);
        return matched.isEmpty() ? null : String.join(", ", matched);
    }

    /** Business accounts carry a distinct {@code company_name}; private/agency-recruiter accounts
     * only have {@code name} (often a person or a recruiter-team label like "Aneta HR"). */
    private String extractCompany(JsonNode user) {
        String companyName = blankToNull(user.path("company_name").asText(""));
        return companyName != null ? companyName : blankToNull(user.path("name").asText(""));
    }

    private List<String> extractLocations(JsonNode offer) {
        List<String> locations = new ArrayList<>();
        String city = offer.path("location").path("city").path("name").asText("").trim();
        if (!city.isEmpty()) {
            locations.add(city);
        } else {
            String region = offer.path("location").path("region").path("name").asText("").trim();
            if (!region.isEmpty()) locations.add(region);
        }
        if (isRemotePossible(offer.path("params"))) locations.add("Remote");
        return locations;
    }

    private boolean isRemotePossible(JsonNode params) {
        if (!params.isArray()) return false;
        for (JsonNode param : params) {
            if (!"workplace".equals(param.path("key").asText(""))) continue;
            for (JsonNode key : param.path("value").path("key")) {
                if ("remote_work_possibility".equals(key.asText(""))) return true;
            }
        }
        return false;
    }

    /** Salary lives as a {@code type: "salary"} entry in the flat {@code params} array, not a
     * top-level field. */
    private String extractSalary(JsonNode params) {
        if (!params.isArray()) return null;
        for (JsonNode param : params) {
            if (!"salary".equals(param.path("key").asText(""))) continue;
            JsonNode value = param.path("value");

            if (value.path("arranged").asBoolean(false)) return "Do uzgodnienia";

            long from = value.path("from").asLong(0);
            long to = value.path("to").asLong(0);
            if (from == 0 && to == 0) return null;
            String range = from == to || from == 0 ? String.valueOf(to)
                    : to == 0 ? String.valueOf(from)
                    : from + "-" + to;

            String currency = value.path("currency").asText("").trim();
            String unit = switch (value.path("type").asText("")) {
                case "hourly" -> "godz.";
                case "monthly" -> "mies.";
                case "weekly" -> "tydz.";
                case "daily" -> "dzień";
                default -> "";
            };
            String grossLabel = value.path("gross").asBoolean(true) ? "brutto" : "netto";

            StringBuilder sb = new StringBuilder(range);
            if (!currency.isEmpty()) sb.append(' ').append(currency);
            if (!unit.isEmpty()) sb.append('/').append(unit);
            sb.append(" (").append(grossLabel).append(')');
            return sb.toString();
        }
        return null;
    }

    private String extractDescription(String html) {
        if (html == null || html.isBlank()) return null;
        String text = Jsoup.parse(html).text().trim();
        return text.isEmpty() ? null : text;
    }

    /** created_time is RFC3339 with a +02:00/+01:00 offset; falls back to the raw string if it doesn't parse. */
    private String formatPostedAt(String rawDate) {
        if (rawDate == null || rawDate.isBlank()) return null;
        try {
            return OffsetDateTime.parse(rawDate).format(DateTimeFormatter.ofPattern("dd.MM.yyyy"));
        } catch (Exception e) {
            return rawDate;
        }
    }

    private static String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s;
    }
}

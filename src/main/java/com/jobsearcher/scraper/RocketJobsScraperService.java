package com.jobsearcher.scraper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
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
import java.util.Optional;
import java.util.Set;
import java.util.stream.StreamSupport;

/**
 * The candidate-api offers endpoint has no search/category query param (verified live — every
 * value tried returns the same global newest-first feed), so unlike NoFluffJobs/BulldogJob/etc.
 * relevance is applied client-side against each offer's title/requiredSkills, same idiom as
 * {@link HimalayasScraperService#isRelevant}.
 */
@Service
public class RocketJobsScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(RocketJobsScraperService.class);
    private static final String BASE_URL   = "https://rocketjobs.pl";
    private static final String OFFERS_URL = BASE_URL + "/api/candidate-api/offers";
    private static final int    PAGE_SIZE  = 50;
    private static final int    MAX_PAGES  = 10;   // cap at 500 offers per run

    private static final Set<String> RELEVANT_TERMS = Set.of("java", "kotlin", "spring", "backend");

    private final JobSearcherProperties properties;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;

    public RocketJobsScraperService(JobSearcherProperties properties,
                                    RestTemplate restTemplate,
                                    ObjectMapper objectMapper) {
        this.properties    = properties;
        this.restTemplate  = restTemplate;
        this.objectMapper  = objectMapper;
    }

    @Override
    public boolean isRefreshAvailable() {
        return true;
    }

    @Override
    public Optional<JobPosting> fetchSingleJob(String jobId, String url) {
        String slug = url.replace(BASE_URL + "/oferta-pracy/", "");
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36");
            headers.set("Accept", "application/json");
            headers.set("Referer", url);

            ResponseEntity<String> resp = restTemplate.exchange(
                    OFFERS_URL + "/" + slug, HttpMethod.GET, new HttpEntity<>(headers), String.class);

            if (!resp.getStatusCode().is2xxSuccessful() || resp.getBody() == null) {
                log.warn("RocketJobs refresh: HTTP {} for {}", resp.getStatusCode(), slug);
                return Optional.empty();
            }

            JsonNode node = objectMapper.readTree(resp.getBody());
            return Optional.ofNullable(parseOffer(node));
        } catch (Exception e) {
            log.error("RocketJobs refresh: failed to fetch {}", slug, e);
            return Optional.empty();
        }
    }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getRocketjobs();
        if (!config.isEnabled()) return List.of();

        List<JobPosting> result = new ArrayList<>();
        Long cursor = null;
        int page = 0;

        while (page < MAX_PAGES) {
            String url = buildUrl(cursor);
            JsonNode body = fetch(url);
            if (body == null) break;

            JsonNode data = body.path("data");
            if (!data.isArray() || data.isEmpty()) break;

            int batchSize = data.size();
            int batchRelevant = 0;
            int batchParsed = 0;
            for (JsonNode node : data) {
                if (!isRelevant(node)) continue;
                batchRelevant++;
                JobPosting job = parseOffer(node);
                if (job != null) {
                    result.add(job);
                    batchParsed++;
                }
            }
            if (batchParsed < batchRelevant) {
                log.warn("RocketJobs: page {} — parsed {}/{} relevant offers (skipped {})",
                        page, batchParsed, batchRelevant, batchRelevant - batchParsed);
            }
            log.debug("RocketJobs: page {} — {}/{} offers relevant", page, batchRelevant, batchSize);

            // cursor-based pagination: meta.next.cursor is null when last page
            JsonNode nextCursor = body.path("meta").path("next").path("cursor");
            if (nextCursor.isNull() || nextCursor.isMissingNode()) break;
            cursor = nextCursor.asLong();
            page++;
        }

        log.info("RocketJobs: fetched {} pages, {} jobs", page + 1, result.size());
        return result;
    }

    private boolean isRelevant(JsonNode node) {
        String title = node.path("title").asText("").toLowerCase();
        for (String term : RELEVANT_TERMS) {
            if (title.contains(term)) return true;
        }
        for (JsonNode skill : node.path("requiredSkills")) {
            String name = skill.path("name").asText("").toLowerCase();
            for (String term : RELEVANT_TERMS) {
                if (name.contains(term)) return true;
            }
        }
        return false;
    }

    private String buildUrl(Long cursor) {
        String url = OFFERS_URL + "?pageSize=" + PAGE_SIZE;
        if (cursor != null) url += "&cursor=" + cursor;
        return url;
    }

    private JsonNode fetch(String url) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36");
            headers.set("Accept", "application/json");
            headers.set("Referer", BASE_URL + "/oferty-pracy");

            ResponseEntity<String> resp = restTemplate.exchange(
                    url, HttpMethod.GET, new HttpEntity<>(headers), String.class);

            if (!resp.getStatusCode().is2xxSuccessful() || resp.getBody() == null) {
                log.warn("RocketJobs: HTTP {} for [{}]", resp.getStatusCode(), url);
                return null;
            }
            return objectMapper.readTree(resp.getBody());

        } catch (Exception e) {
            log.error("RocketJobs: failed to fetch [{}]", url, e);
            return null;
        }
    }

    private JobPosting parseOffer(JsonNode node) {
        // list endpoint returns "guid"; single-offer detail endpoint returns "id" instead
        String guid  = node.path("guid").asText(node.path("id").asText(null));
        String title = node.path("title").asText(null);
        if (guid == null || guid.isBlank() || title == null || title.isBlank()) {
            log.debug("RocketJobs: skipping offer — missing guid/title (guid={}, title={})", guid, title);
            return null;
        }

        String slug    = node.path("slug").asText(guid);
        String company = node.path("companyName").asText(null);

        // location: remote or city name
        String workplaceType = node.path("workplaceType").asText("");
        String city = node.path("city").asText(null);
        List<String> locations = "remote".equalsIgnoreCase(workplaceType)
                ? List.of("Remote")
                : (city != null && !city.isBlank() ? List.of(city) : List.of());

        // salary: pick PLN entry first, fall back to first entry
        String salary = parseSalary(node.path("employmentTypes"));

        // skills: requiredSkills[].name + languages[].code:level
        String skills = parseSkillsAndLanguages(node.path("requiredSkills"), node.path("languages"));

        String url = BASE_URL + "/oferta-pracy/" + slug;

        JobPosting job = new JobPosting();
        job.setJobId("rocketjobs-" + guid);
        job.setTitle(title);
        job.setCompany(company);
        job.setLocations(locations);
        job.setUrl(url);
        job.setSource("RocketJobs");
        job.setSalary(salary);
        job.setSkills(skills);
        job.setDescription(node.path("body").asText(null));
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }

    private String parseSalary(JsonNode employmentTypes) {
        if (!employmentTypes.isArray() || employmentTypes.isEmpty()) return null;

        // prefer the "original" currency entry (not a conversion)
        JsonNode preferred = null;
        for (JsonNode et : employmentTypes) {
            if ("original".equals(et.path("currencySource").asText())) {
                preferred = et;
                break;
            }
        }
        if (preferred == null) preferred = employmentTypes.get(0);

        int from     = preferred.path("from").asInt(0);
        int to       = preferred.path("to").asInt(0);
        String cur   = preferred.path("currency").asText("PLN");
        String type  = preferred.path("type").asText("");
        String unit  = preferred.path("unit").asText("");

        if (from == 0 && to == 0) return null;

        String salary = from + "–" + to + " " + cur;
        if (!unit.isBlank() && !"Month".equalsIgnoreCase(unit)) salary += "/" + unit.toLowerCase();
        if (!type.isBlank()) salary += " (" + type + ")";
        return salary;
    }

    private String parseSkillsAndLanguages(JsonNode requiredSkills, JsonNode languages) {
        List<String> allItems = new ArrayList<>();

        if (requiredSkills.isArray()) {
            StreamSupport.stream(requiredSkills.spliterator(), false)
                    .map(s -> s.path("name").asText("").trim())
                    .filter(s -> !s.isBlank())
                    .forEach(allItems::add);
        }

        if (languages.isArray()) {
            StreamSupport.stream(languages.spliterator(), false)
                    .map(l -> {
                        String name = l.path("code").asText("").trim().toLowerCase();
                        if (name.isBlank()) name = l.path("name").asText("").trim().toLowerCase();
                        String level = l.path("level").asText("").trim().toLowerCase();
                        if (name.isBlank()) return "";
                        return level.isBlank() ? name : name + ":" + level;
                    })
                    .filter(s -> !s.isBlank())
                    .forEach(allItems::add);
        }

        String result = String.join(", ", allItems);
        return result.isBlank() ? null : result;
    }
}

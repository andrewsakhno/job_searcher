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
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

@Service
public class JustJoinItScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(JustJoinItScraperService.class);
    private static final String BASE_URL  = "https://justjoin.it";
    private static final String API_URL   = BASE_URL + "/api/candidate-api/offers";
    private static final int    PAGE_SIZE = 100;
    private static final int    MAX_ITEMS = 1000;

    private final JobSearcherProperties properties;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;

    public JustJoinItScraperService(JobSearcherProperties properties,
                                    RestTemplate restTemplate,
                                    ObjectMapper objectMapper) {
        this.properties     = properties;
        this.restTemplate   = restTemplate;
        this.objectMapper   = objectMapper;
    }

    @Override
    public boolean isRefreshAvailable() {
        return true;
    }

    @Override
    public Optional<JobPosting> fetchSingleJob(String jobId, String url) {
        String slug = url.replace(BASE_URL + "/job-offer/", "");
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36");
            headers.set("Accept", "application/json");
            headers.set("Referer", url);

            ResponseEntity<String> resp = restTemplate.exchange(
                    API_URL + "/" + slug, HttpMethod.GET, new HttpEntity<>(headers), String.class);

            if (!resp.getStatusCode().is2xxSuccessful() || resp.getBody() == null) {
                log.warn("JustJoinIt refresh: HTTP {} for {}", resp.getStatusCode(), slug);
                return Optional.empty();
            }

            JsonNode node = objectMapper.readTree(resp.getBody());
            return Optional.ofNullable(parseOffer(node));
        } catch (Exception e) {
            log.error("JustJoinIt refresh: failed to fetch {}", slug, e);
            return Optional.empty();
        }
    }

    @Override
    public List<JobPosting> fetchJobs() {
        if (!properties.getScrapers().getJustjoinit().isEnabled()) return List.of();

        List<JobPosting> result = new ArrayList<>();
        int from = 0;

        while (from < MAX_ITEMS) {
            JsonNode body = fetch(from);
            if (body == null) break;

            JsonNode data = body.path("data");
            if (!data.isArray() || data.isEmpty()) break;

            int batchSize = data.size();
            int batchParsed = 0;
            for (JsonNode node : data) {
                JobPosting job = parseOffer(node);
                if (job != null) {
                    result.add(job);
                    batchParsed++;
                }
            }
            if (batchParsed < batchSize) {
                log.warn("JustJoinIt: offset {} — parsed {}/{} offers (skipped {})",
                        from, batchParsed, batchSize, batchSize - batchParsed);
            }

            JsonNode nextCursor = body.path("meta").path("next").path("cursor");
            if (nextCursor.isNull() || nextCursor.isMissingNode()) break;
            from = nextCursor.asInt();
        }

        log.info("JustJoinIt API: fetched up to offset {}, {} jobs", from, result.size());
        return result;
    }

    private JsonNode fetch(int from) {
        try {
            String url = API_URL + "?from=" + from + "&itemsCount=" + PAGE_SIZE
                    + "&categories=java&currency=pln&orderBy=descending&sortBy=publishedAt";

            HttpHeaders headers = new HttpHeaders();
            headers.set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36");
            headers.set("Accept", "application/json");
            headers.set("Referer", BASE_URL + "/job-offers/all-locations/java");

            ResponseEntity<String> resp = restTemplate.exchange(
                    url, HttpMethod.GET, new HttpEntity<>(headers), String.class);

            if (!resp.getStatusCode().is2xxSuccessful() || resp.getBody() == null) {
                log.warn("JustJoinIt: HTTP {} at offset {}", resp.getStatusCode(), from);
                return null;
            }
            return objectMapper.readTree(resp.getBody());

        } catch (Exception e) {
            log.error("JustJoinIt: failed to fetch at offset {}", from, e);
            return null;
        }
    }

    private JobPosting parseOffer(JsonNode node) {
        String slug  = node.path("slug").asText(null);
        String title = node.path("title").asText(null);
        if (slug == null || slug.isBlank() || title == null || title.isBlank()) {
            log.debug("JustJoinIt: skipping offer — missing slug/title (slug={}, title={})", slug, title);
            return null;
        }

        String company       = node.path("companyName").asText(null);
        String workplaceType = node.path("workplaceType").asText("");
        String city          = node.path("city").asText(null);
        List<String> locations = "remote".equalsIgnoreCase(workplaceType)
                ? (city != null && !city.isBlank() ? List.of("Remote", city) : List.of("Remote"))
                : (city != null && !city.isBlank() ? List.of(city) : List.of());
        String salary        = parseSalary(node.path("employmentTypes"));
        JsonNode requiredSkills = node.path("requiredSkills");
        JsonNode listLanguages  = node.path("languages");
        JsonNode languages      = listLanguages.isArray() && !listLanguages.isEmpty()
                ? listLanguages
                : (requiredSkills.isArray() && !requiredSkills.isEmpty()
                        ? fetchDetailLanguages(slug)
                        : objectMapper.missingNode());
        String skills           = parseSkillsAndLanguages(requiredSkills, languages);

        JobPosting job = new JobPosting();
        job.setJobId("justjoinit-" + slug);
        job.setTitle(title);
        job.setCompany(company);
        job.setLocations(locations);
        job.setUrl(BASE_URL + "/job-offer/" + slug);
        job.setSource("JustJoinIt");
        job.setSalary(salary);
        job.setSkills(skills);
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }

    private JsonNode fetchDetailLanguages(String slug) {
        try {
            String url = API_URL + "/" + slug;

            HttpHeaders headers = new HttpHeaders();
            headers.set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36");
            headers.set("Accept", "application/json");
            headers.set("Referer", BASE_URL + "/job-offer/" + slug);

            ResponseEntity<String> resp = restTemplate.exchange(
                    url, HttpMethod.GET, new HttpEntity<>(headers), String.class);

            if (!resp.getStatusCode().is2xxSuccessful() || resp.getBody() == null) {
                log.warn("JustJoinIt detail: HTTP {} for slug {}", resp.getStatusCode(), slug);
                return objectMapper.missingNode();
            }

            JsonNode detail = objectMapper.readTree(resp.getBody());
            JsonNode languages = detail.path("data").path("languages");
            if (!languages.isArray()) languages = detail.path("languages");
            return languages;

        } catch (Exception e) {
            log.warn("JustJoinIt detail: failed to fetch languages for slug {}", slug, e);
            return objectMapper.missingNode();
        }
    }

    private String parseSalary(JsonNode employmentTypes) {
        if (!employmentTypes.isArray() || employmentTypes.size() == 0) return null;

        JsonNode preferred = null;
        for (JsonNode et : employmentTypes) {
            if ("original".equals(et.path("currencySource").asText())) {
                preferred = et;
                break;
            }
        }
        if (preferred == null) preferred = employmentTypes.get(0);

        int from = preferred.path("from").asInt(0);
        int to   = preferred.path("to").asInt(0);
        if (from == 0 && to == 0) return null;

        String cur  = preferred.path("currency").asText("PLN");
        String type = preferred.path("type").asText("");
        String unit = preferred.path("unit").asText("");

        String salary = from + "–" + to + " " + cur;
        if (!unit.isBlank() && !"Month".equalsIgnoreCase(unit)) salary += "/" + unit.toLowerCase();
        if (!type.isBlank()) salary += " (" + type + ")";
        return salary;
    }

    private String parseSkillsAndLanguages(JsonNode requiredSkills, JsonNode languages) {
        List<String> allItems = new ArrayList<>();

        if (requiredSkills.isArray()) {
            StreamSupport.stream(requiredSkills.spliterator(), false)
                    .map(s -> {
                        String name = s.path("name").asText("").trim().toLowerCase();
                        String level = s.path("level").asText("").trim().toLowerCase();
                        if (name.isBlank()) return "";
                        return level.isBlank() ? name : name + ":" + level;
                    })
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

package com.jobsearcher.scraper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.service.JobFilterService;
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
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

@Service
public class JustJoinItScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(JustJoinItScraperService.class);
    private static final String BASE_URL  = "https://justjoin.it";
    private static final String API_URL   = BASE_URL + "/api/candidate-api/offers";
    private static final int    PAGE_SIZE = 100;
    private static final int    MAX_ITEMS = 1000;

    private final JobFilterService filterService;
    private final JobSearcherProperties properties;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;

    public JustJoinItScraperService(JobFilterService filterService,
                                    JobSearcherProperties properties,
                                    RestTemplate restTemplate,
                                    ObjectMapper objectMapper) {
        this.filterService  = filterService;
        this.properties     = properties;
        this.restTemplate   = restTemplate;
        this.objectMapper   = objectMapper;
    }

    @Override
    public List<JobPosting> fetchJobs() {
        if (!properties.getScrapers().getJustjoinit().isEnabled()) return List.of();

        List<String> filter = filterService.parse(properties.getSearch().getFilter());
        List<JobPosting> result = new ArrayList<>();
        int from = 0;

        while (from < MAX_ITEMS) {
            JsonNode body = fetch(from);
            if (body == null) break;

            JsonNode data = body.path("data");
            if (!data.isArray() || data.size() == 0) break;

            for (JsonNode node : data) {
                JobPosting job = parseOffer(node);
                if (job == null) continue;
                String searchText = job.getTitle()
                        + " " + (job.getSkills() != null ? job.getSkills() : "");
                if (filterService.matches(searchText, filter)) {
                    result.add(job);
                }
            }

            JsonNode nextCursor = body.path("meta").path("next").path("cursor");
            if (nextCursor.isNull() || nextCursor.isMissingNode()) break;
            from = nextCursor.asInt();
        }

        log.info("JustJoinIt API: fetched up to offset {}, {} jobs passed filter", from, result.size());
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
            log.error("JustJoinIt: failed to fetch at offset {}: {}", from, e.getMessage());
            return null;
        }
    }

    private JobPosting parseOffer(JsonNode node) {
        String slug  = node.path("slug").asText(null);
        String title = node.path("title").asText(null);
        if (slug == null || slug.isBlank() || title == null || title.isBlank()) return null;

        String company       = node.path("companyName").asText(null);
        String workplaceType = node.path("workplaceType").asText("");
        String city          = node.path("city").asText(null);
        String location      = "remote".equalsIgnoreCase(workplaceType) ? "Remote" : city;
        String salary        = parseSalary(node.path("employmentTypes"));
        String skills        = parseSkills(node.path("requiredSkills"));

        JobPosting job = new JobPosting();
        job.setJobId("justjoinit-" + slug);
        job.setTitle(title);
        job.setCompany(company);
        job.setLocation(location);
        job.setUrl(BASE_URL + "/job-offer/" + slug);
        job.setSource("JustJoinIt");
        job.setSalary(salary);
        job.setSkills(skills);
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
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

    private String parseSkills(JsonNode requiredSkills) {
        if (!requiredSkills.isArray() || requiredSkills.size() == 0) return null;
        String skills = StreamSupport.stream(requiredSkills.spliterator(), false)
                .map(s -> s.path("name").asText("").trim())
                .filter(s -> !s.isBlank())
                .collect(Collectors.joining(", "));
        return skills.isBlank() ? null : skills;
    }
}

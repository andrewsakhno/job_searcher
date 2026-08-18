package com.jobsearcher.scraper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JobType;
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
import java.util.Set;

/**
 * Scraper for https://remoteok.com/api — public JSON feed of the latest ~100 remote job
 * postings across all categories (general board, not IT-scoped). The {@code tags}/{@code category}
 * query params advertised in various third-party write-ups do NOT filter server-side (verified:
 * identical response regardless of the tag passed) — the endpoint always returns the same fixed
 * "latest 100" window. Relevance is therefore applied client-side against each job's {@code tags}.
 *
 * The first element of the response array is always a legal notice, not a job (no {@code id} field).
 */
@Service
public class RemoteOkScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(RemoteOkScraperService.class);
    private static final String DEFAULT_URL = "https://remoteok.com/api";

    private static final Set<String> RELEVANT_TAGS = Set.of("java", "kotlin", "spring", "backend");

    private final JobSearcherProperties properties;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;

    public RemoteOkScraperService(JobSearcherProperties properties,
                                   RestTemplate restTemplate,
                                   ObjectMapper objectMapper) {
        this.properties = properties;
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public String getName() { return "RemoteOK"; }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getRemoteok();
        if (!config.isEnabled()) return List.of();

        List<String> urls = config.getUrls().isEmpty() ? List.of(DEFAULT_URL) : config.getUrls();

        List<JobPosting> result = new ArrayList<>();
        for (String url : urls) {
            JsonNode body = fetch(url);
            if (body == null || !body.isArray()) continue;

            int parsed = 0;
            for (JsonNode node : body) {
                if (!node.has("id")) continue; // legal notice entry
                if (!isRelevant(node)) continue;

                JobPosting job = parseJob(node);
                if (job != null) {
                    result.add(job);
                    parsed++;
                }
            }
            log.info("RemoteOK: [{}] → {} relevant jobs", url, parsed);
        }

        log.info("RemoteOK: total {} jobs", result.size());
        return result;
    }

    private boolean isRelevant(JsonNode node) {
        JsonNode tagsNode = node.path("tags");
        if (!tagsNode.isArray()) return false;
        for (JsonNode tag : tagsNode) {
            if (RELEVANT_TAGS.contains(tag.asText("").toLowerCase())) return true;
        }
        return false;
    }

    private JsonNode fetch(String url) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36");
            headers.set("Accept", "application/json");

            ResponseEntity<String> resp = restTemplate.exchange(
                    url, HttpMethod.GET, new HttpEntity<>(headers), String.class);

            if (!resp.getStatusCode().is2xxSuccessful() || resp.getBody() == null) {
                log.warn("RemoteOK: HTTP {} for [{}]", resp.getStatusCode(), url);
                return null;
            }
            return objectMapper.readTree(resp.getBody());

        } catch (Exception e) {
            log.error("RemoteOK: failed to fetch [{}]", url, e);
            return null;
        }
    }

    private JobPosting parseJob(JsonNode node) {
        String id = node.path("id").asText(null);
        String title = node.path("position").asText(null);
        if (id == null || id.isBlank() || title == null || title.isBlank()) {
            log.debug("RemoteOK: skipping job — missing id/position");
            return null;
        }

        String company = node.path("company").asText(null);
        String url = node.path("url").asText(node.path("apply_url").asText(null));

        String location = node.path("location").asText("").trim();
        // RemoteOK locations often trail with a stray comma, e.g. "Minneapolis, "
        location = location.replaceAll(",\\s*$", "");
        List<String> locations = location.isBlank()
                ? List.of("Remote")
                : List.of("Remote", location);

        long salaryMin = node.path("salary_min").asLong(0);
        long salaryMax = node.path("salary_max").asLong(0);
        String salary = (salaryMin > 0 || salaryMax > 0)
                ? salaryMin + "–" + salaryMax + " USD"
                : null;

        JsonNode tagsNode = node.path("tags");
        String skills = null;
        if (tagsNode.isArray() && !tagsNode.isEmpty()) {
            List<String> tags = new ArrayList<>();
            for (JsonNode tag : tagsNode) {
                String t = tag.asText("").trim();
                if (!t.isBlank()) tags.add(t);
            }
            if (!tags.isEmpty()) skills = String.join(", ", tags);
        }

        JobType jobType = tagsNode.isArray() && contains(tagsNode, "part time") ? JobType.TASK : JobType.VACANCY;

        JobPosting job = new JobPosting();
        job.setJobId("remoteok-" + id);
        job.setTitle(title);
        job.setCompany(company);
        job.setLocations(locations);
        job.setUrl(url);
        job.setSource("RemoteOK");
        job.setSalary(salary);
        job.setSkills(skills);
        job.setDescription(node.path("description").asText(null));
        job.setJobType(jobType);
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }

    private boolean contains(JsonNode tagsNode, String value) {
        for (JsonNode tag : tagsNode) {
            if (value.equalsIgnoreCase(tag.asText(""))) return true;
        }
        return false;
    }
}

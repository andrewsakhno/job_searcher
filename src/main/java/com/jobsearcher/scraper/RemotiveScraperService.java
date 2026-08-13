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
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Service
public class RemotiveScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(RemotiveScraperService.class);

    private final JobSearcherProperties properties;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;

    public RemotiveScraperService(JobSearcherProperties properties,
                                  RestTemplate restTemplate,
                                  ObjectMapper objectMapper) {
        this.properties   = properties;
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getRemotive();
        if (!config.isEnabled()) return List.of();

        List<JobPosting> result = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();

        for (String url : config.getUrls()) {
            JsonNode body = fetch(url);
            if (body == null) continue;

            JsonNode jobs = body.path("jobs");
            if (!jobs.isArray() || jobs.isEmpty()) {
                log.warn("Remotive: no jobs in response for [{}]", url);
                continue;
            }

            int parsed = 0;
            for (JsonNode node : jobs) {
                String id = node.path("id").asText(null);
                if (id == null || seenIds.contains(id)) continue;
                seenIds.add(id);

                JobPosting job = parseJob(node);
                if (job != null) {
                    result.add(job);
                    parsed++;
                }
            }
            log.info("Remotive: [{}] → {} jobs", url, parsed);
        }

        log.info("Remotive: total {} jobs across {} URLs", result.size(), config.getUrls().size());
        return result;
    }

    private JsonNode fetch(String url) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36");
            headers.set("Accept", "application/json");

            ResponseEntity<String> resp = restTemplate.exchange(
                    url, HttpMethod.GET, new HttpEntity<>(headers), String.class);

            if (!resp.getStatusCode().is2xxSuccessful() || resp.getBody() == null) {
                log.warn("Remotive: HTTP {} for [{}]", resp.getStatusCode(), url);
                return null;
            }
            return objectMapper.readTree(resp.getBody());

        } catch (Exception e) {
            log.error("Remotive: failed to fetch [{}]", url, e);
            return null;
        }
    }

    private JobPosting parseJob(JsonNode node) {
        String id    = node.path("id").asText(null);
        String title = node.path("title").asText(null);
        if (id == null || id.isBlank() || title == null || title.isBlank()) {
            log.debug("Remotive: skipping job — missing id/title");
            return null;
        }

        String company = node.path("company_name").asText(null);
        String url     = node.path("url").asText(null);

        String salary = node.path("salary").asText("").trim();
        if (salary.isBlank()) salary = null;

        String description = node.path("description").asText(null);

        JobType jobType = toJobType(node.path("job_type").asText(""));

        // candidate_required_location is a free-text string (e.g. "Worldwide", "Brazil", or a long
        // "Country A; Country B; ..." eligibility list); all Remotive jobs are remote, so fall back
        // to "Remote" when blank
        String rawLocation = node.path("candidate_required_location").asText("").trim();
        List<String> locations = rawLocation.isBlank() ? List.of("Remote") : LocationParser.parse(rawLocation);

        // tags are short skill/technology tokens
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

        JobPosting job = new JobPosting();
        job.setJobId("remotive-" + id);
        job.setTitle(title);
        job.setCompany(company);
        job.setLocations(locations);
        job.setUrl(url);
        job.setSource("Remotive");
        job.setSalary(salary);
        job.setSkills(skills);
        job.setDescription(description);
        job.setJobType(jobType);
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }

    private JobType toJobType(String raw) {
        return "full_time".equalsIgnoreCase(raw) ? JobType.VACANCY : JobType.TASK;
    }
}

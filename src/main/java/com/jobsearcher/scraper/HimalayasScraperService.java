package com.jobsearcher.scraper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JobType;
import com.jobsearcher.model.Skill;
import com.jobsearcher.service.SkillCanonicalizationService;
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
import java.util.Map;
import java.util.Set;

/**
 * Scraper for https://himalayas.app/jobs/api — public JSON feed, newest-first, all-remote board.
 * The API hard-caps {@code limit} at 20 regardless of the value requested, and neither
 * {@code searchTerm}/{@code category}/{@code categories[]} narrow the result set server-side
 * (verified: identical listing for every value tried) — it always returns the same global
 * newest-first feed via {@code offset} pagination. Relevance is therefore applied client-side
 * against each job's {@code categories}, and pagination stops once postings fall outside
 * {@code maxAgeDays} (if configured) or a hard page-count safety cap is hit, since the feed
 * has 100k+ total jobs and cannot be filtered upstream.
 */
@Service
public class HimalayasScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(HimalayasScraperService.class);
    private static final String DEFAULT_URL = "https://himalayas.app/jobs/api";
    private static final int PAGE_SIZE = 20;
    private static final int MAX_PAGES = 25;

    private static final Set<String> RELEVANT_CATEGORIES = Set.of(
            "java", "java-developer", "kotlin", "spring", "backend", "backend-developer",
            "back-end-developer", "software-engineer", "software-development");

    private final JobSearcherProperties properties;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final SkillCanonicalizationService skillCanonicalizationService;

    public HimalayasScraperService(JobSearcherProperties properties,
                                    RestTemplate restTemplate,
                                    ObjectMapper objectMapper,
                                    SkillCanonicalizationService skillCanonicalizationService) {
        this.properties = properties;
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
        this.skillCanonicalizationService = skillCanonicalizationService;
    }

    @Override
    public String getName() { return "Himalayas"; }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getHimalayas();
        if (!config.isEnabled()) return List.of();

        String baseUrl = config.getUrls().isEmpty() ? DEFAULT_URL : config.getUrls().get(0);
        LocalDateTime cutoff = config.getMaxAgeDays() > 0
                ? LocalDateTime.now().minusDays(config.getMaxAgeDays())
                : null;

        Map<String, Skill> skillCache = skillCanonicalizationService.loadSkillCache();
        List<JobPosting> result = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        int offset = 0;

        for (int page = 0; page < MAX_PAGES; page++, offset += PAGE_SIZE) {
            JsonNode body = fetch(baseUrl, offset);
            if (body == null) break;

            JsonNode jobs = body.path("jobs");
            if (!jobs.isArray() || jobs.isEmpty()) break;

            boolean pastCutoff = false;
            for (JsonNode node : jobs) {
                if (cutoff != null) {
                    long pubDateEpoch = node.path("pubDate").asLong(0);
                    if (pubDateEpoch > 0) {
                        LocalDateTime pubDate = java.time.Instant.ofEpochSecond(pubDateEpoch)
                                .atZone(java.time.ZoneId.systemDefault()).toLocalDateTime();
                        if (pubDate.isBefore(cutoff)) {
                            pastCutoff = true;
                            continue;
                        }
                    }
                }

                if (!isRelevant(node)) continue;

                JobPosting job = parseJob(node, skillCache);
                if (job != null && seenIds.add(job.getJobId())) result.add(job);
            }

            if (pastCutoff) {
                log.info("Himalayas: reached maxAgeDays cutoff at offset {}", offset);
                break;
            }
        }

        log.info("Himalayas: total {} relevant jobs", result.size());
        return result;
    }

    private boolean isRelevant(JsonNode node) {
        JsonNode categories = node.path("categories");
        if (categories.isArray()) {
            for (JsonNode c : categories) {
                if (RELEVANT_CATEGORIES.contains(c.asText("").toLowerCase())) return true;
            }
        }
        String title = node.path("title").asText("").toLowerCase();
        return title.contains("java") || title.contains("kotlin") || title.contains("spring");
    }

    private JsonNode fetch(String baseUrl, int offset) {
        try {
            String separator = baseUrl.contains("?") ? "&" : "?";
            String url = baseUrl + separator + "limit=" + PAGE_SIZE + "&offset=" + offset;

            HttpHeaders headers = new HttpHeaders();
            headers.set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36");
            headers.set("Accept", "application/json");

            ResponseEntity<String> resp = restTemplate.exchange(
                    url, HttpMethod.GET, new HttpEntity<>(headers), String.class);

            if (!resp.getStatusCode().is2xxSuccessful() || resp.getBody() == null) {
                log.warn("Himalayas: HTTP {} at offset {}", resp.getStatusCode(), offset);
                return null;
            }
            return objectMapper.readTree(resp.getBody());

        } catch (Exception e) {
            log.error("Himalayas: failed to fetch at offset {}", offset, e);
            return null;
        }
    }

    private JobPosting parseJob(JsonNode node, Map<String, Skill> skillCache) {
        String guid = node.path("guid").asText(null);
        String title = node.path("title").asText(null);
        if (guid == null || guid.isBlank() || title == null || title.isBlank()) {
            log.debug("Himalayas: skipping job — missing guid/title");
            return null;
        }

        String company = node.path("companyName").asText(null);
        String url = node.path("applicationLink").asText(guid);

        List<String> restrictionNames = new ArrayList<>();
        JsonNode restrictions = node.path("locationRestrictions");
        if (restrictions.isArray()) {
            for (JsonNode loc : restrictions) {
                String l = loc.asText("").trim();
                if (!l.isBlank()) restrictionNames.add(l);
            }
        }
        List<String> locations = new ArrayList<>();
        locations.add(restrictionNames.isEmpty()
                ? "Remote"
                : "Remote (" + String.join(", ", restrictionNames) + " only)");

        double minSalary = node.path("minSalary").asDouble(0);
        double maxSalary = node.path("maxSalary").asDouble(0);
        String salary = null;
        if (minSalary > 0 || maxSalary > 0) {
            String currency = node.path("currency").asText("USD");
            String period = node.path("salaryPeriod").asText("");
            salary = (long) minSalary + "–" + (long) maxSalary + " " + currency;
            if (!period.isBlank() && !"yearly".equalsIgnoreCase(period)) salary += "/" + period;
        }

        String skills = extractSkills(node, skillCache);

        String employmentType = node.path("employmentType").asText("");
        JobType jobType = employmentType.toLowerCase().contains("full") ? JobType.VACANCY : JobType.TASK;

        JobPosting job = new JobPosting();
        job.setJobId("himalayas-" + guid.replaceAll("[^a-zA-Z0-9]+", "-"));
        job.setTitle(title);
        job.setCompany(company);
        job.setLocations(locations);
        job.setUrl(url);
        job.setSource("Himalayas");
        job.setSalary(salary);
        job.setSkills(skills);
        job.setDescription(node.path("description").asText(null));
        job.setJobType(jobType);
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }

    /**
     * Prefers the feed's fine-grained {@code categories} (SEO slugs like {@code "Senior-Golang-
     * Architect"}) tokenized and matched against the known {@code skills} vocabulary, since it carries
     * real technology names {@code parentCategories} (a handful of coarse buckets like {@code
     * "Developer"}) doesn't. Falls back to {@code parentCategories} verbatim when no known skill is
     * recognized, so a job never ends up with fewer tags than before this method existed.
     */
    private String extractSkills(JsonNode node, Map<String, Skill> skillCache) {
        List<String> categoryTerms = new ArrayList<>();
        JsonNode categories = node.path("categories");
        if (categories.isArray()) {
            for (JsonNode c : categories) {
                String t = c.asText("").trim();
                if (!t.isBlank()) categoryTerms.add(t);
            }
        }
        List<String> matched = skillCanonicalizationService.matchKnownSkills(categoryTerms, skillCache);
        if (!matched.isEmpty()) return String.join(", ", matched);

        JsonNode parentCategories = node.path("parentCategories");
        List<String> cats = new ArrayList<>();
        if (parentCategories.isArray()) {
            for (JsonNode c : parentCategories) {
                String t = c.asText("").trim();
                if (!t.isBlank()) cats.add(t);
            }
        }
        return cats.isEmpty() ? null : String.join(", ", cats);
    }
}

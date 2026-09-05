package com.jobsearcher.scraper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.StreamSupport;

/**
 * Scraper for https://inhire.io (inhire.pl redirects here).
 *
 * All publicly visible job offers are retrieved via a single POST endpoint:
 *   POST https://inhire.io/getAllOffersNonAuth
 *   Body: {"page": N, "salary": 0, "salary_currency": "PLN",
 *          "dont_show_offers_without_salary": false}
 * Returns {"result":"ok","response":[...]} with 50 offers per page.
 * An empty "response" array signals the last page.
 *
 * The endpoint carries no search/category filter, so — same idiom as
 * {@link HimalayasScraperService#isRelevant} / {@link RocketJobsScraperService#isRelevant} —
 * relevance is applied client-side against each offer's title/skills/roles.
 *
 * Config entry (application.yml):
 *   scrapers.inhire.enabled: true
 */
@Service
public class InhireScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(InhireScraperService.class);

    private static final String API_URL     = "https://inhire.io/getAllOffersNonAuth";
    private static final String DETAILS_URL = "https://inhire.io/getOfferDetails";
    private static final String PRACA_URL   = "https://inhire.io/praca/";
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final int MAX_PAGES = 100;

    private static final Set<String> RELEVANT_TERMS = Set.of("java", "kotlin", "spring", "backend");

    private final JobSearcherProperties properties;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;

    public InhireScraperService(JobSearcherProperties properties,
                                RestTemplate restTemplate,
                                ObjectMapper objectMapper) {
        this.properties   = properties;
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public String getName() {
        return "InHire";
    }

    @Override
    public boolean isRefreshAvailable() { return true; }

    @Override
    public Optional<JobPosting> fetchSingleJob(String jobId, String url) {
        log.info("InHire fetchSingleJob: searching API for {}", jobId);
        for (int page = 1; page <= MAX_PAGES; page++) {
            List<JobPosting> batch = fetchPage(page);
            if (batch.isEmpty()) break;
            Optional<JobPosting> found = batch.stream()
                    .filter(j -> jobId.equals(j.getJobId()))
                    .findFirst();
            if (found.isPresent()) {
                log.info("InHire fetchSingleJob: found {} on page {}", jobId, page);
                JobPosting job = found.get();
                job.setDescription(fetchDescription(jobId, url));
                return Optional.of(job);
            }
        }
        log.warn("InHire fetchSingleJob: {} not found in active listings", jobId);
        return Optional.empty();
    }

    /**
     * The listing endpoint's {@code job_offer_text} is always empty; the full HTML description
     * only comes back from this separate detail endpoint (mirrors the XHR the SPA detail page
     * itself makes — the static HTML at {@code url} is a client-rendered shell with no description).
     */
    private String fetchDescription(String jobId, String url) {
        try {
            int rpId = Integer.parseInt(jobId.substring("inhire-".length()));

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.set("User-Agent", USER_AGENT);
            headers.set("Referer", url);

            Map<String, Object> body = Map.of("recruitment_process_id", rpId);

            ResponseEntity<String> resp = restTemplate.postForEntity(
                    DETAILS_URL,
                    new HttpEntity<>(objectMapper.writeValueAsString(body), headers),
                    String.class);

            if (!resp.getStatusCode().is2xxSuccessful() || resp.getBody() == null) {
                log.warn("InHire: getOfferDetails for {} returned HTTP {}", jobId, resp.getStatusCode());
                return null;
            }

            JsonNode root = objectMapper.readTree(resp.getBody());
            if (!"ok".equals(root.path("result").asText())) {
                log.warn("InHire: getOfferDetails for {} returned result={}", jobId, root.path("result").asText());
                return null;
            }

            String text = root.path("response").path("job_offer_text").asText(null);
            return blankToNull(text);

        } catch (Exception e) {
            log.warn("InHire: getOfferDetails for {} failed: {}", jobId, e.getMessage());
            return null;
        }
    }

    @Override
    public List<JobPosting> fetchJobs() {
        if (!properties.getScrapers().getInhire().isEnabled()) return List.of();

        List<JobPosting> all = new ArrayList<>();
        for (int page = 1; page <= MAX_PAGES; page++) {
            List<JobPosting> batch = fetchPage(page);
            if (batch.isEmpty()) break;
            for (JobPosting job : batch) {
                if (isRelevant(job)) all.add(job);
            }
        }
        log.info("InHire: {} relevant jobs", all.size());
        return all;
    }

    private boolean isRelevant(JobPosting job) {
        String title = job.getTitle() != null ? job.getTitle().toLowerCase() : "";
        for (String term : RELEVANT_TERMS) {
            if (title.contains(term)) return true;
        }
        String skills = job.getSkills() != null ? job.getSkills().toLowerCase() : "";
        String roles = job.getRoles() != null ? job.getRoles().toLowerCase() : "";
        for (String term : RELEVANT_TERMS) {
            if (skills.contains(term) || roles.contains(term)) return true;
        }
        return false;
    }

    private List<JobPosting> fetchPage(int page) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.set("User-Agent", USER_AGENT);
            headers.set("Referer", "https://inhire.io/oferty-pracy");

            Map<String, Object> body = new HashMap<>();
            body.put("page", page);
            body.put("salary", 0);
            body.put("salary_currency", "PLN");
            body.put("dont_show_offers_without_salary", false);

            ResponseEntity<String> resp = restTemplate.postForEntity(
                    API_URL,
                    new HttpEntity<>(objectMapper.writeValueAsString(body), headers),
                    String.class);

            if (!resp.getStatusCode().is2xxSuccessful() || resp.getBody() == null) {
                log.warn("InHire: page {} returned HTTP {}", page, resp.getStatusCode());
                return List.of();
            }

            JsonNode root = objectMapper.readTree(resp.getBody());
            if (!"ok".equals(root.path("result").asText())) {
                log.warn("InHire: page {} returned result={}", page, root.path("result").asText());
                return List.of();
            }

            JsonNode response = root.path("response");
            if (!response.isArray() || response.isEmpty()) return List.of();

            List<JobPosting> jobs = new ArrayList<>();
            int total = response.size();
            for (JsonNode node : response) {
                JobPosting job = parseOffer(node);
                if (job != null) jobs.add(job);
            }
            if (jobs.size() < total) {
                log.warn("InHire: page {} — parsed {}/{} offers (skipped {})", page, jobs.size(), total, total - jobs.size());
            }
            return jobs;

        } catch (Exception e) {
            log.error("InHire: page {} failed", page, e);
            return List.of();
        }
    }

    private JobPosting parseOffer(JsonNode node) {
        int rpId = node.path("recruitment_process_id").asInt(0);
        if (rpId == 0) {
            log.debug("InHire: skipping offer — missing recruitment_process_id");
            return null;
        }

        String title = node.path("process_title").asText("").trim();
        if (title.isEmpty()) {
            log.debug("InHire: skipping offer {} — empty process_title", rpId);
            return null;
        }

        String company  = node.path("company_name").asText(null);
        String citiesRaw = node.path("cities").asText(null);
        List<String> locations = LocationParser.parse(citiesRaw);
        String salary   = parseSalary(node.path("salary"));

        JsonNode extra  = node.path("offerAdditionalFields");
        String  rpUrl   = extra.path("rp_url").asText("").trim();
        String  url     = rpUrl.isEmpty() ? "https://inhire.io/oferty-pracy" : PRACA_URL + rpUrl;

        JobPosting job = new JobPosting();
        List<String> skillList = new ArrayList<>();
        String skillsRaw = blankToNull(node.path("skills").asText(null));
        if (skillsRaw != null) {
            for (String s : skillsRaw.split(",")) {
                String t = s.trim();
                if (!t.isEmpty()) skillList.add(t);
            }
        }
        List<String> roleList = extractRoles(node);

        job.setJobId("inhire-" + rpId);
        job.setTitle(title);
        job.setCompany(company);
        job.setLocations(locations);
        job.setUrl(url);
        job.setSource("InHire");
        job.setSalary(salary);
        job.setSkills(skillList.isEmpty() ? null : String.join(",", skillList));
        job.setRoles(roleList.isEmpty() ? null : String.join(",", roleList));
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }

    private List<String> extractRoles(JsonNode node) {
        JsonNode roles = node.path("roles");
        if (roles.isArray()) {
            return StreamSupport.stream(roles.spliterator(), false)
                    .map(r -> r.isTextual() ? r.asText() : r.path("name").asText())
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .toList();
        }
        String text = roles.asText("").trim();
        if (!text.isEmpty()) {
            return List.of(text.split(",\\s*"));
        }
        return List.of();
    }

    private String parseSalary(JsonNode salary) {
        if (salary.isMissingNode() || salary.isNull()) return null;
        for (String key : new String[]{"contract", "permanent", "contract_of_mandate", "contract_for_specific_work"}) {
            String val = salary.path(key).asText("").trim();
            if (!val.isEmpty()) return val;
        }
        return null;
    }

    private static String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s;
    }
}

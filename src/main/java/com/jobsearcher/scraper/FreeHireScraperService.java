package com.jobsearcher.scraper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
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
import java.util.Optional;
import java.util.Set;

/**
 * Scraper for https://freehire.dev — a job-listing aggregator that itself ingests
 * postings originally sourced from many other boards (jobnet, oracle, greenhouse, etc.),
 * some of which overlap with jobs this app already scrapes directly.
 *
 * REST API: GET /api/v1/jobs/search (faceted search — plain GET /jobs ignores facet
 * filters entirely), Bearer token auth, {@code data[]} + {@code meta.total} envelope,
 * pagination via limit (max 100) / offset (offset+limit capped at 10000 by the API).
 *
 * {@code /jobs/search}'s own {@code description} field is truncated to ~1000 chars
 * (confirmed against the live API — a full description there was 991 chars ending
 * mid-sentence, the same job's {@code GET /jobs/{slug}} came back at 3898); fetchJobs()
 * stores that truncated preview as a better-than-nothing fallback, and fetchSingleJob()
 * re-fetches the single-job endpoint for the untruncated text before CV-match scoring
 * (see CvMatchService.refreshBeforeScore), the same pattern as ITDS/StartupJobs/InHire.
 *
 * {@code @Order(LOWEST_PRECEDENCE)} makes this the last bean in the injected
 * {@code List<JobScraper>}, so it drains last in {@code JobSearchAgentService.drainStaging}.
 * Cross-source dedup there (real-URL match, see {@code JobPostingRepository.findPrimaryId})
 * makes the FIRST-saved row primary — draining last means an already-scraped duplicate from a
 * more specific scraper wins as primary, and this scraper's copy is the one recorded as
 * {@code duplicate_of} it, not the other way round.
 */
@Service
@Order(Ordered.LOWEST_PRECEDENCE)
public class FreeHireScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(FreeHireScraperService.class);

    private static final int PAGE_SIZE = 100;
    private static final int DEEP_PAGING_LIMIT = 10_000; // API rejects offset + limit > 10000

    // Worldwide-remote postings list dozens of countries in the "location" field (e.g.
    // "Australia, Austria, Bahrain, ..., Vietnam"), which can exceed staging_jobs_*.location's
    // VARCHAR(500) and abort the whole insert batch — cap the token count defensively.
    private static final int MAX_LOCATION_TOKENS = 10;
    private static final int MAX_LOCATION_LENGTH = 480;

    private final JobSearcherProperties properties;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;

    public FreeHireScraperService(JobSearcherProperties properties,
                                   RestTemplate restTemplate,
                                   ObjectMapper objectMapper) {
        this.properties = properties;
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getFreehire();
        if (!config.isEnabled()) return List.of();

        String apiKey = config.getApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            log.warn("FreeHire: no api-key configured, skipping.");
            return List.of();
        }

        List<JobPosting> result = new ArrayList<>();
        Set<String> seenSlugs = new HashSet<>();

        for (String baseUrl : config.getUrls()) {
            int parsed = 0;
            int offset = 0;

            while (offset < DEEP_PAGING_LIMIT) {
                String url = baseUrl
                        + (baseUrl.contains("?") ? "&" : "?")
                        + "limit=" + PAGE_SIZE + "&offset=" + offset;

                JsonNode body = fetch(url, apiKey);
                if (body == null) break;

                JsonNode jobs = body.path("data");
                if (!jobs.isArray() || jobs.isEmpty()) break;

                for (JsonNode node : jobs) {
                    String slug = node.path("public_slug").asText(null);
                    if (slug == null || slug.isBlank() || seenSlugs.contains(slug)) continue;
                    seenSlugs.add(slug);

                    JobPosting job = parseJob(node);
                    if (job != null) {
                        result.add(job);
                        parsed++;
                    }
                }

                int total = body.path("meta").path("total").asInt(0);
                offset += PAGE_SIZE;
                if (offset >= total || jobs.size() < PAGE_SIZE) break;
            }
            log.info("FreeHire: [{}] → {} jobs", baseUrl, parsed);
        }

        log.info("FreeHire: total {} jobs across {} URLs", result.size(), config.getUrls().size());
        return result;
    }

    @Override
    public boolean isRefreshAvailable() {
        return true;
    }

    @Override
    public Optional<JobPosting> fetchSingleJob(String jobId, String url) {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getFreehire();
        String apiKey = config.getApiKey();
        if (apiKey == null || apiKey.isBlank()) return Optional.empty();
        if (jobId == null || !jobId.startsWith("freehire-")) return Optional.empty();

        String slug = jobId.substring("freehire-".length());
        JsonNode body = fetch("https://freehire.dev/api/v1/jobs/" + slug, apiKey);
        if (body == null) return Optional.empty();

        JsonNode node = body.path("data");
        if (node.isMissingNode() || node.isNull()) return Optional.empty();

        return Optional.ofNullable(parseJob(node));
    }

    private JsonNode fetch(String url, String apiKey) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.set("Authorization", "Bearer " + apiKey);
            headers.set("Accept", "application/json");

            ResponseEntity<String> resp = restTemplate.exchange(
                    url, HttpMethod.GET, new HttpEntity<>(headers), String.class);

            if (!resp.getStatusCode().is2xxSuccessful() || resp.getBody() == null) {
                log.warn("FreeHire: HTTP {} for [{}]", resp.getStatusCode(), url);
                return null;
            }
            return objectMapper.readTree(resp.getBody());

        } catch (Exception e) {
            log.error("FreeHire: failed to fetch [{}]", url, e);
            return null;
        }
    }

    private JobPosting parseJob(JsonNode node) {
        String slug  = node.path("public_slug").asText(null);
        String title = node.path("title").asText(null);
        if (slug == null || slug.isBlank() || title == null || title.isBlank()) {
            log.debug("FreeHire: skipping job — missing slug/title");
            return null;
        }

        String company  = node.path("company").asText(null);
        String url       = node.path("url").asText(null);
        String description = node.path("description").asText(null);

        List<String> locations = parseLocations(node.path("location").asText("").trim());
        if (locations.isEmpty()) {
            locations = parseLocations(String.join(", ", fallbackLocationTokens(node)));
        }

        JsonNode skillsNode = node.path("skills");
        String skills = null;
        if (skillsNode.isArray() && !skillsNode.isEmpty()) {
            List<String> tokens = new ArrayList<>();
            for (JsonNode s : skillsNode) {
                String t = s.asText("").trim();
                if (!t.isBlank()) tokens.add(t);
            }
            if (!tokens.isEmpty()) skills = String.join(", ", tokens);
        }

        String salary = buildSalary(node.path("enrichment"));

        JobPosting job = new JobPosting();
        job.setJobId("freehire-" + slug);
        job.setTitle(title);
        job.setCompany(company);
        job.setLocations(locations);
        job.setUrl(url);
        job.setSource("FreeHire");
        job.setSubSource(subSourceOf(url, node));
        job.setSalary(salary);
        job.setSkills(skills);
        job.setDescription(description);
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }

    /**
     * The job's real originating domain (e.g. {@code careers.hellofresh.com}, {@code pl.whatjobs.com}) —
     * FreeHire's own {@code url} always points at the external board the posting was pulled from,
     * never at freehire.dev itself, so this is a meaningful "which site did this actually come from"
     * signal even where the destination is an ad-tech redirect (whatjobs.com) rather than the job
     * page proper. Surfaced to the UI as the {@code subSource} smart-filter column.
     */
    private String hostOf(String url) {
        if (url == null || url.isBlank()) return null;
        try {
            String host = java.net.URI.create(url).getHost();
            return host == null ? null : host.toLowerCase();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * {@link #hostOf(String)}, falling back to the FreeHire API's own {@code source} field (the
     * provider/ATS key it harvested the posting through, e.g. {@code greenhouse}, {@code erecruiter},
     * {@code arbeitnow} — see {@code jobview.Job.Source} in the FreeHire codebase) when the job's
     * {@code url} is missing or unparseable and the host can't be derived at all.
     */
    private String subSourceOf(String url, JsonNode node) {
        String host = hostOf(url);
        if (host != null) return host;
        String source = node.path("source").asText(null);
        return (source == null || source.isBlank()) ? null : source.toLowerCase();
    }

    /**
     * Some sources (e.g. successfactors — see its {@code Provider()} comment in the FreeHire
     * codebase) never populate the free-text {@code location} field; FreeHire still derives
     * {@code cities}/{@code countries}/{@code regions} for these via its own LLM enrichment, so
     * fall back to those structured facets — cities first (human-readable, e.g. "Gdańsk"), then
     * countries, then regions (both terse ISO-ish codes, e.g. "pl"/"eu", uppercased for display).
     */
    private List<String> fallbackLocationTokens(JsonNode node) {
        List<String> cities = textArray(node.path("cities"));
        if (!cities.isEmpty()) return cities;

        List<String> countries = textArray(node.path("countries"));
        if (!countries.isEmpty()) return upperCased(countries);

        return upperCased(textArray(node.path("regions")));
    }

    private List<String> textArray(JsonNode arrayNode) {
        List<String> out = new ArrayList<>();
        if (arrayNode.isArray()) {
            for (JsonNode n : arrayNode) {
                String t = n.asText("").trim();
                if (!t.isBlank()) out.add(t);
            }
        }
        return out;
    }

    private List<String> upperCased(List<String> tokens) {
        List<String> out = new ArrayList<>(tokens.size());
        for (String t : tokens) out.add(t.toUpperCase(java.util.Locale.ROOT));
        return out;
    }

    private List<String> parseLocations(String raw) {
        if (raw.isBlank()) return List.of();

        List<String> tokens = new ArrayList<>();
        for (String t : raw.split(",\\s*")) {
            if (!t.isBlank()) tokens.add(t.trim());
        }
        if (tokens.isEmpty()) return List.of();

        if (tokens.size() > MAX_LOCATION_TOKENS) {
            tokens = new ArrayList<>(tokens.subList(0, MAX_LOCATION_TOKENS));
            tokens.add("+" + (raw.split(",\\s*").length - MAX_LOCATION_TOKENS) + " more");
        }

        // Belt-and-braces: staging_jobs_*.location is VARCHAR(500) and the whole insert
        // batch aborts if one row overflows it, so cap the joined length too.
        String joined = String.join(",", tokens);
        if (joined.length() <= MAX_LOCATION_LENGTH) return tokens;

        List<String> trimmed = new ArrayList<>();
        int len = 0;
        for (String t : tokens) {
            len += t.length() + 1;
            if (len > MAX_LOCATION_LENGTH) break;
            trimmed.add(t);
        }
        return trimmed.isEmpty() ? List.of(tokens.get(0)) : trimmed;
    }

    private String buildSalary(JsonNode enrichment) {
        if (enrichment == null || enrichment.isMissingNode()) return null;

        boolean hasMin = enrichment.hasNonNull("salary_min");
        boolean hasMax = enrichment.hasNonNull("salary_max");
        if (!hasMin && !hasMax) return null;

        int min = enrichment.path("salary_min").asInt(-1);
        int max = enrichment.path("salary_max").asInt(-1);
        String currency = enrichment.path("salary_currency").asText("");
        String period    = enrichment.path("salary_period").asText("");

        StringBuilder sb = new StringBuilder();
        if (hasMin && hasMax && min != max) sb.append(min).append('–').append(max);
        else sb.append(hasMin ? min : max);
        if (!currency.isBlank()) sb.append(' ').append(currency);
        if (!period.isBlank()) sb.append(" /").append(period);
        return sb.toString();
    }
}

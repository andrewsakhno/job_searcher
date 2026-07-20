package com.jobsearcher.scraper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.NoFluffJobsLocationMap;
import com.jobsearcher.repository.NoFluffJobsLocationMapRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class NoFluffJobsScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(NoFluffJobsScraperService.class);
    private static final String BASE_URL = "https://nofluffjobs.com";
    private static final int MAX_PAGES = 20;

    private static final Set<String> CRITERIA_PARAMS =
            Set.of("requirement", "category", "seniority", "employment", "keyword", "city");

    private static final Map<String, String> JOB_LANGUAGE_MAP = Map.ofEntries(
            Map.entry("en", "english"),
            Map.entry("pl", "polish"),
            Map.entry("de", "german"),
            Map.entry("fr", "french"),
            Map.entry("uk", "ukrainian"),
            Map.entry("ru", "russian"),
            Map.entry("es", "spanish"),
            Map.entry("it", "italian"),
            Map.entry("pt", "portuguese"),
            Map.entry("nl", "dutch"),
            Map.entry("cs", "czech"),
            Map.entry("sk", "slovak"),
            Map.entry("hu", "hungarian"),
            Map.entry("ro", "romanian")
    );

    private final JobSearcherProperties properties;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final NoFluffJobsLocationMapRepository locationMapRepo;

    public NoFluffJobsScraperService(JobSearcherProperties properties,
                                     RestTemplate restTemplate,
                                     ObjectMapper objectMapper,
                                     NoFluffJobsLocationMapRepository locationMapRepo) {
        this.properties = properties;
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
        this.locationMapRepo = locationMapRepo;
    }

    @Override
    public boolean isRefreshAvailable() { return true; }

    @Override
    public boolean supportsUrl(String url) {
        return url != null && url.contains("nofluffjobs.com");
    }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getNofluffjobs();
        if (!config.isEnabled()) return List.of();

        Map<String, String> locationMap = locationMapRepo.findAll().stream()
                .collect(Collectors.toMap(
                        NoFluffJobsLocationMap::getUrlLocation,
                        NoFluffJobsLocationMap::getRealLocation
                ));

        List<JobPosting> all = new ArrayList<>();
        for (String urlTemplate : config.getUrls()) {
            all.addAll(fetchPaginated(urlTemplate, locationMap));
        }
        return all;
    }

    /**
     * API format: POST /api/search/posting?limit=N&offset=K&salaryCurrency=PLN&salaryPeriod=month&region=pl
     * Body: {"page": 1, "criteriaSearch": {"requirement": ["java"], ...}}
     *
     * Pagination uses offset in the query string (not page in the body).
     * The URL template may include criteria params (requirement, category, etc.) which are
     * extracted from the URL, stripped from the query string, and placed into criteriaSearch.
     */
    private List<JobPosting> fetchPaginated(String urlTemplate, Map<String, String> locationMap) {
        int qIdx = urlTemplate.indexOf('?');
        String endpoint = qIdx >= 0 ? urlTemplate.substring(0, qIdx) : urlTemplate;
        String queryString = qIdx >= 0 ? urlTemplate.substring(qIdx + 1) : "";

        Map<String, List<String>> allParams = parseQueryStringMultivalue(queryString);
        Map<String, List<String>> criteriaParams = new LinkedHashMap<>();
        Map<String, String> queryParams = new LinkedHashMap<>();

        for (Map.Entry<String, List<String>> e : allParams.entrySet()) {
            if (CRITERIA_PARAMS.contains(e.getKey())) {
                criteriaParams.put(e.getKey(), e.getValue());
            } else {
                queryParams.put(e.getKey(), e.getValue().get(0));
            }
        }

        int limit = queryParams.containsKey("limit") ? Integer.parseInt(queryParams.get("limit")) : 50;
        String body = buildBody(criteriaParams);

        List<JobPosting> all = new ArrayList<>();
        int totalCount = 0;
        int offset = 0;
        for (int page = 0; page < MAX_PAGES; page++) {
            queryParams.put("offset", String.valueOf(offset));
            String url = buildApiUrl(endpoint, queryParams);

            JsonNode root = fetchPost(url, body);
            if (root == null) break;

            if (totalCount == 0) {
                totalCount = root.path("totalCount").asInt(0);
                if (totalCount == 0) totalCount = root.path("total").asInt(0);
                log.info("NoFluffJobs: totalCount={}", totalCount);
            }

            JsonNode postings = root.path("postings");
            if (!postings.isArray() || postings.isEmpty()) {
                log.debug("NoFluffJobs offset {}: no postings", offset);
                break;
            }

            int batchSize = postings.size();
            int parsed = 0;
            for (JsonNode node : postings) {
                JobPosting job = parsePosting(node, locationMap);
                if (job != null) {
                    all.add(job);
                    parsed++;
                }
            }
            if (parsed < batchSize) {
                log.warn("NoFluffJobs offset {}: parsed {}/{} (skipped {})", offset, parsed, batchSize, batchSize - parsed);
            } else {
                log.info("NoFluffJobs offset {}: {} postings", offset, parsed);
            }

            offset += batchSize;
            if (totalCount > 0 && offset >= totalCount) break;
            if (batchSize < limit) break;
        }
        return all;
    }

    private String buildApiUrl(String endpoint, Map<String, String> queryParams) {
        if (queryParams.isEmpty()) return endpoint;
        StringBuilder sb = new StringBuilder(endpoint).append('?');
        queryParams.forEach((k, v) -> sb.append(k).append('=').append(v).append('&'));
        sb.setLength(sb.length() - 1);
        return sb.toString();
    }

    private String buildBody(Map<String, List<String>> criteriaParams) {
        try {
            ObjectNode body = objectMapper.createObjectNode();
            if (!criteriaParams.isEmpty()) {
                ObjectNode cs = body.putObject("criteriaSearch");
                for (Map.Entry<String, List<String>> e : criteriaParams.entrySet()) {
                    ArrayNode arr = cs.putArray(e.getKey());
                    e.getValue().forEach(arr::add);
                }
            }
            return objectMapper.writeValueAsString(body);
        } catch (Exception e) {
            log.error("NoFluffJobs: failed to build request body", e);
            return "{}";
        }
    }

    private Map<String, List<String>> parseQueryStringMultivalue(String queryString) {
        Map<String, List<String>> params = new LinkedHashMap<>();
        if (queryString == null || queryString.isBlank()) return params;
        for (String pair : queryString.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String key = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
                String value = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                params.computeIfAbsent(key, k -> new ArrayList<>()).add(value);
            }
        }
        return params;
    }

    private JsonNode fetchPost(String url, String jsonBody) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36");
            headers.set("Accept", "application/json");
            headers.set("Origin", BASE_URL);
            headers.set("Referer", BASE_URL + "/pl/");
            headers.setContentType(MediaType.APPLICATION_JSON);

            ResponseEntity<String> response = restTemplate.exchange(
                    URI.create(url), HttpMethod.POST,
                    new HttpEntity<>(jsonBody, headers),
                    String.class);

            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
                log.warn("NoFluffJobs: unexpected status {} for [{}]", response.getStatusCode(), url);
                return null;
            }
            return objectMapper.readTree(response.getBody());
        } catch (Exception e) {
            log.error("NoFluffJobs: failed to fetch [{}]", url, e);
            return null;
        }
    }

    private JobPosting parsePosting(JsonNode node, Map<String, String> locationMap) {
        String id = node.path("id").asText(null);
        if (id == null || id.isBlank()) {
            log.debug("NoFluffJobs: skipping posting — missing id");
            return null;
        }

        String title = node.path("title").asText(null);
        if (title == null || title.isBlank()) {
            log.debug("NoFluffJobs: skipping posting {} — missing title", id);
            return null;
        }

        String companyName = node.path("name").asText(null);
        String urlSlug = node.path("url").asText(id);

        JobPosting job = new JobPosting();
        job.setJobId("nofluffjobs-" + id);
        job.setTitle(title);
        job.setCompany(companyName);
        job.setLocations(resolveLocation(id, locationMap));
        job.setUrl(BASE_URL + "/pl/job/" + urlSlug);
        job.setSource("NoFluffJobs");
        job.setSalary(parseSalary(node.path("salary")));
        job.setSkills(parseSkills(node));
        job.setDescription(parseDescription(node));
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }

    /**
     * Only present on the SSR single-job payload ({@code details.description} — offer intro/tasks HTML,
     * {@code specs.dailyTasks} — array of task strings, {@code requirements.description} — requirements/
     * nice-to-have HTML); the batch listing API's posting nodes carry none of these, so this yields null
     * on initial scrape and is only populated via single-job refresh.
     */
    private String parseDescription(JsonNode node) {
        StringBuilder sb = new StringBuilder();

        String offer = node.path("details").path("description").asText(null);
        if (offer != null && !offer.isBlank()) {
            sb.append(offer);
        }

        JsonNode dailyTasks = node.path("specs").path("dailyTasks");
        if (dailyTasks.isArray() && !dailyTasks.isEmpty()) {
            if (sb.length() > 0) sb.append("\n\n");
            sb.append("<p><strong>Daily tasks</strong></p><ul>");
            for (JsonNode task : dailyTasks) {
                sb.append("<li>").append(task.asText()).append("</li>");
            }
            sb.append("</ul>");
        }

        String requirements = node.path("requirements").path("description").asText(null);
        if (requirements != null && !requirements.isBlank()) {
            if (sb.length() > 0) sb.append("\n\n");
            sb.append(requirements);
        }

        return sb.length() > 0 ? sb.toString() : null;
    }

    /**
     * Extracts the NFJ location slug from the posting id and maps it to a real location name.
     * Each NFJ posting id ends with a location slug (voivodeship or city), optionally followed
     * by a numeric disambiguator (e.g., "java-developer-company-masovian-3").
     * Falls back to API location.places[].city parsing if no mapping is found.
     */
    private List<String> resolveLocation(String nfjId, Map<String, String> locationMap) {
        String stripped = nfjId.replaceAll("-\\d+$", "");
        String strippedNorm = normalize(stripped);
        String matchedSlug = locationMap.keySet().stream()
                .filter(slug -> strippedNorm.endsWith("-" + normalize(slug)))
                .max(Comparator.comparingInt(String::length))
                .orElse(null);

        if (matchedSlug != null) {
            return List.of(locationMap.get(matchedSlug));
        }

        log.warn("NoFluffJobs: unknown location slug in posting id '{}' — add it to nofluffjobs_location_map", nfjId);
        return List.of();
    }

    private static String normalize(String s) {
        String decomposed = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD);
        return decomposed.replaceAll("\\p{InCombiningDiacriticalMarks}+", "").toLowerCase();
    }

    private String parseSalary(JsonNode salaryNode) {
        if (salaryNode.isMissingNode() || salaryNode.isNull()) return null;
        long from = salaryNode.path("from").asLong(0);
        long to = salaryNode.path("to").asLong(0);
        if (from == 0 && to == 0) return null;
        String currency = salaryNode.path("currency").asText("PLN");
        String type = salaryNode.path("type").asText("");
        return from + "–" + to + " " + currency + (type.isBlank() ? "" : " (" + type + ")");
    }

    @Override
    public Optional<JobPosting> fetchSingleJob(String jobId, String url) {
        Map<String, String> locationMap = locationMapRepo.findAll().stream()
                .collect(Collectors.toMap(m -> m.getUrlLocation(), m -> m.getRealLocation()));

        log.info("NoFluffJobs fetchSingleJob: fetching page {}", url);
        try {
            Document doc = Jsoup.connect(url)
                    .userAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "pl-PL,pl;q=0.9,en-US;q=0.8")
                    .timeout(30_000)
                    .get();

            // Angular Universal SSR stores HTTP transfer state in <script id="serverApp-state">
            Element appStateEl = doc.selectFirst("script#serverApp-state");
            if (appStateEl != null) {
                String raw = appStateEl.html();
                if (raw.contains("%7B") || raw.contains("%22")) {
                    raw = java.net.URLDecoder.decode(raw, StandardCharsets.UTF_8);
                }
                log.debug("NoFluffJobs fetchSingleJob: serverApp-state (3000): {}", raw.substring(0, Math.min(3000, raw.length())));
                JsonNode state = objectMapper.readTree(raw);

                // NFJ Angular app caches API responses as "/posting/{slug}?..." in serverApp-state
                for (java.util.Map.Entry<String, JsonNode> entry : (Iterable<java.util.Map.Entry<String, JsonNode>>) () -> state.fields()) {
                    if (!entry.getKey().startsWith("/posting/")) continue;

                    JsonNode val = entry.getValue();
                    // Angular HttpClient may wrap response: {"body":{...},"headers":{...},"status":200}
                    JsonNode candidate = val.has("body") ? val.path("body") : val;
                    log.info("NoFluffJobs fetchSingleJob: found /posting/ key '{}', parsing...", entry.getKey());

                    JobPosting job = parsePosting(candidate, locationMap);
                    if (job != null) return Optional.of(job);

                    log.warn("NoFluffJobs fetchSingleJob: parsePosting returned null. candidate (500): {}",
                            candidate.toString().substring(0, Math.min(500, candidate.toString().length())));
                    return Optional.empty();
                }

                List<String> keys = new ArrayList<>();
                state.fieldNames().forEachRemaining(keys::add);
                log.warn("NoFluffJobs fetchSingleJob: no /posting/ key found in serverApp-state. Keys: {}", keys);
                return Optional.empty();
            }

            // Fallback log — identify the actual container for future support
            String scriptIds = doc.select("script[id]").stream()
                    .map(Element::id).collect(Collectors.joining(", "));
            log.warn("NoFluffJobs fetchSingleJob: no known SSR container on page {}. script[id] tags: [{}]", url, scriptIds);
            return Optional.empty();

        } catch (Exception e) {
            log.error("NoFluffJobs fetchSingleJob failed for [{}]: {}", url, e.getMessage());
            return Optional.empty();
        }
    }

    private String parseSkills(JsonNode node) {
        List<String> items = new ArrayList<>();

        // Batch API format: tiles.values[{type, value}]
        JsonNode tiles = node.path("tiles").path("values");
        log.debug("NoFluffJobs parseSkills: tiles.values={}", tiles);
        if (tiles.isArray()) {
            for (JsonNode tile : tiles) {
                String type = tile.path("type").asText("");
                String val = tile.path("value").asText("").trim().toLowerCase();
                if (val.isBlank()) continue;
                if ("requirement".equals(type)) {
                    if (!items.contains(val)) items.add(val);
                } else if ("nice_to_have".equals(type) || "nice-to-have".equals(type)) {
                    String nthVal = val + ":nth";
                    if (!items.contains(nthVal)) items.add(nthVal);
                } else if ("jobLanguage".equals(type)) {
                    String langName = JOB_LANGUAGE_MAP.getOrDefault(val, val);
                    if (!items.contains(langName)) items.add(langName);
                } else if (!"category".equals(type)) {
                    log.warn("NoFluffJobs: unknown tile type='{}' value='{}'", type, val);
                }
            }
        }

        // SSR page format: requirements.musts / requirements.nices / requirements.languages
        if (items.isEmpty()) {
            JsonNode reqNode = node.path("requirements");
            JsonNode musts = reqNode.path("musts");
            JsonNode nices = reqNode.path("nices");
            JsonNode languages = reqNode.path("languages");
            if (musts.isArray()) {
                for (JsonNode skill : musts) {
                    String val = skill.path("value").asText("").trim().toLowerCase();
                    if (!val.isBlank() && !items.contains(val)) items.add(val);
                }
            }
            if (nices.isArray()) {
                for (JsonNode skill : nices) {
                    String val = skill.path("value").asText("").trim().toLowerCase();
                    if (!val.isBlank()) {
                        String nthVal = val + ":nth";
                        if (!items.contains(nthVal)) items.add(nthVal);
                    }
                }
            }
            if (languages.isArray()) {
                for (JsonNode lang : languages) {
                    String val = lang.path("code").asText("").trim().toLowerCase();
                    if (!val.isBlank()) {
                        String langName = JOB_LANGUAGE_MAP.getOrDefault(val, val);
                        if (!items.contains(langName)) items.add(langName);
                    }
                }
            }
        }

        if (items.isEmpty()) {
            String tech = node.path("technology").asText(null);
            if (tech == null || tech.isBlank()) tech = node.path("basics").path("technology").asText(null);
            if (tech != null && !tech.isBlank()) items.add(tech.toLowerCase());
        }

        String result = String.join(", ", items);
        return result.isBlank() ? null : result;
    }

}

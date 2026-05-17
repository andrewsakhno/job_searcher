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
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;

@Service
public class NoFluffJobsScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(NoFluffJobsScraperService.class);
    private static final String BASE_URL = "https://nofluffjobs.com";

    private final JobFilterService filterService;
    private final JobSearcherProperties properties;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;

    public NoFluffJobsScraperService(JobFilterService filterService,
                                     JobSearcherProperties properties,
                                     RestTemplate restTemplate,
                                     ObjectMapper objectMapper) {
        this.filterService = filterService;
        this.properties = properties;
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getNofluffjobs();
        if (!config.isEnabled()) return List.of();

        List<String> filter = filterService.parse(properties.getSearch().getFilter());
        List<JobPosting> all = new ArrayList<>();
        for (String url : config.getUrls()) {
            all.addAll(fetchFromApi(url, filter));
        }
        return all;
    }

    private List<JobPosting> fetchFromApi(String apiUrl, List<String> filter) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36");
            headers.set("Accept", "application/json");
            headers.set("Origin", "https://nofluffjobs.com");
            headers.set("Referer", "https://nofluffjobs.com/pl/");
            headers.setContentType(MediaType.APPLICATION_JSON);

            ResponseEntity<String> response = restTemplate.exchange(
                    apiUrl, HttpMethod.POST, new HttpEntity<>("{}", headers), String.class);

            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
                log.warn("NoFluffJobs: unexpected status {} for [{}]", response.getStatusCode(), apiUrl);
                return List.of();
            }

            JsonNode root = objectMapper.readTree(response.getBody());
            JsonNode postings = root.path("postings");
            if (!postings.isArray()) {
                log.warn("NoFluffJobs: 'postings' field missing or not an array in response from [{}]", apiUrl);
                return List.of();
            }

            List<JobPosting> result = new ArrayList<>();
            for (JsonNode node : postings) {
                JobPosting job = parsePosting(node);
                if (job != null) {
                    String searchText = job.getTitle() + " " + job.getCompany() + " " + job.getLocation()
                            + " " + node.path("technology").toString();
                    if (filterService.matches(searchText, filter)) {
                        result.add(job);
                    }
                }
            }

            log.info("NoFluffJobs [{}]: {} postings, {} passed filter", apiUrl, postings.size(), result.size());
            return result;

        } catch (Exception e) {
            log.error("NoFluffJobs: failed to fetch [{}]: {}", apiUrl, e.getMessage());
            return List.of();
        }
    }

    private JobPosting parsePosting(JsonNode node) {
        String id = node.path("id").asText(null);
        if (id == null || id.isBlank()) return null;

        String title = node.path("title").asText(null);
        if (title == null || title.isBlank()) return null;

        String name = node.path("name").asText(id);
        String companyName = node.path("company").path("name").asText(null);

        // Location: fullyRemote or list of cities
        String location;
        if (node.path("location").path("fullyRemote").asBoolean(false)) {
            location = "Remote";
        } else {
            JsonNode colocated = node.path("location").path("colocated");
            StringJoiner cities = new StringJoiner(", ");
            if (colocated.isArray()) {
                for (JsonNode loc : colocated) {
                    String city = loc.path("city").asText(null);
                    if (city != null) cities.add(city);
                }
            }
            location = cities.length() > 0 ? cities.toString() : null;
        }

        // Salary
        String salary = null;
        JsonNode salaryNode = node.path("salary");
        if (!salaryNode.isMissingNode()) {
            int from = salaryNode.path("from").asInt(0);
            int to = salaryNode.path("to").asInt(0);
            String currency = salaryNode.path("currency").asText("PLN");
            String type = salaryNode.path("type").asText("");
            if (from > 0 || to > 0) {
                salary = from + "–" + to + " " + currency + (type.isBlank() ? "" : " (" + type + ")");
            }
        }

        String url = BASE_URL + "/pl/job/" + name;

        JobPosting job = new JobPosting();
        job.setJobId("nofluffjobs-" + id);
        job.setTitle(title);
        job.setCompany(companyName);
        job.setLocation(location);
        job.setUrl(url);
        job.setSource("NoFluffJobs");
        job.setSalary(salary);
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }
}

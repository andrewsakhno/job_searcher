package com.jobsearcher.scraper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Scraper for https://itds.pl (ITDS Polska — IT recruitment agency).
 *
 * The /it-jobs/ page server-renders the first 12 cards; further pages are
 * loaded via WordPress AJAX:
 *   POST /wp-admin/admin-ajax.php
 *     action=load_more_jobs &amp; nonce=&lt;from WP_DATA on /it-jobs/&gt; &amp; paged=N
 * Response is JSON {success, data: {html}} with the same card markup.
 *
 * Config entry (application.yml):
 *   scrapers.itds-polska.enabled: true
 */
@Service
public class ItdsPolskaScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(ItdsPolskaScraperService.class);

    private static final String LIST_URL = "https://itds.pl/it-jobs/";
    private static final String AJAX_URL = "https://itds.pl/wp-admin/admin-ajax.php";
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final int MAX_PAGES = 30;

    private static final Pattern NONCE_PATTERN = Pattern.compile(
            "WP_DATA\\s*=\\s*\\{[^}]*?\"nonce\"\\s*:\\s*\"([a-f0-9]+)\"");

    private final JobSearcherProperties properties;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;

    public ItdsPolskaScraperService(JobSearcherProperties properties,
                                    RestTemplate restTemplate,
                                    ObjectMapper objectMapper) {
        this.properties = properties;
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public String getName() {
        return "ITDS Polska";
    }

    @Override
    public boolean isRefreshAvailable() {
        return true;
    }

    @Override
    public Optional<JobPosting> fetchSingleJob(String jobId, String url) {
        try {
            Document doc = Jsoup.connect(url)
                    .userAgent(USER_AGENT)
                    .timeout(30_000)
                    .get();

            // Scope to the job's own <main> — the "Similar offers" sidebar sits outside it and
            // reuses the same salary/skill/location markup, which would otherwise get scraped too.
            Element main = doc.selectFirst("main.grid.grid-cols-1.gap-y-30");
            if (main == null) {
                log.warn("ITDS Polska: fetchSingleJob {} — no <main> content found: {}", jobId, url);
                return Optional.empty();
            }

            Element h1 = main.selectFirst("h1");
            String title = h1 != null ? h1.text().trim() : null;
            if (title == null || title.isEmpty()) {
                log.warn("ITDS Polska: fetchSingleJob {} — no <h1> title found", jobId);
                return Optional.empty();
            }

            String salary = buildSalary(main);
            String skills = buildSkills(main);
            List<String> locations = buildLocations(main);

            Element descriptionEl = main.selectFirst("div.cms-job");
            String description = descriptionEl != null ? descriptionEl.html() : null;

            JobPosting job = new JobPosting();
            job.setJobId(jobId);
            job.setTitle(title);
            job.setCompany("ITDS");
            job.setLocations(locations);
            job.setUrl(url);
            job.setSource("ITDS Polska");
            job.setSalary(salary);
            job.setSkills(skills);
            job.setDescription(description);
            return Optional.of(job);
        } catch (Exception e) {
            log.warn("ITDS Polska: fetchSingleJob {} — fetch failed: {}", jobId, e.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getItdsPolska();
        if (!config.isEnabled()) return List.of();

        List<JobPosting> all = new ArrayList<>();
        Map<String, String> cookies;
        String nonce;
        int maxPages;

        try {
            Connection.Response resp = Jsoup.connect(LIST_URL)
                    .userAgent(USER_AGENT)
                    .timeout(30_000)
                    .execute();
            Document doc = resp.parse();
            cookies = resp.cookies();
            all.addAll(parseJobs(doc));
            nonce = extractNonce(doc.outerHtml());
            maxPages = extractMaxPages(doc);
        } catch (Exception e) {
            log.error("ITDS Polska: initial fetch failed", e);
            return all;
        }

        if (nonce == null) {
            log.warn("ITDS Polska: nonce not found in WP_DATA, returning {} jobs from first page only",
                    all.size());
            return all;
        }

        int limit = Math.min(maxPages, MAX_PAGES);
        for (int page = 2; page <= limit; page++) {
            List<JobPosting> pageJobs = fetchAjaxPage(nonce, cookies, page);
            if (pageJobs.isEmpty()) break;
            all.addAll(pageJobs);
        }

        log.info("ITDS Polska: {} jobs ({} pages)", all.size(), limit);
        return all;
    }

    private List<JobPosting> fetchAjaxPage(String nonce, Map<String, String> cookies, int page) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
            headers.set("X-Requested-With", "XMLHttpRequest");
            headers.set("User-Agent", USER_AGENT);
            headers.set("Referer", LIST_URL);
            if (cookies != null && !cookies.isEmpty()) {
                String cookieStr = cookies.entrySet().stream()
                        .map(e -> e.getKey() + "=" + e.getValue())
                        .collect(Collectors.joining("; "));
                headers.set("Cookie", cookieStr);
            }

            MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
            body.add("action", "load_more_jobs");
            body.add("nonce", nonce);
            body.add("paged", String.valueOf(page));

            ResponseEntity<String> resp = restTemplate.exchange(
                    AJAX_URL, HttpMethod.POST, new HttpEntity<>(body, headers), String.class);

            if (!resp.getStatusCode().is2xxSuccessful() || resp.getBody() == null) {
                log.warn("ITDS Polska: AJAX page {} returned HTTP {}", page, resp.getStatusCode());
                return List.of();
            }

            JsonNode root = objectMapper.readTree(resp.getBody());
            if (!root.path("success").asBoolean(false)) {
                log.warn("ITDS Polska: AJAX page {} returned success=false: {}",
                        page, root.path("data").asText(""));
                return List.of();
            }
            String html = root.path("data").path("html").asText("");
            if (html.isBlank()) return List.of();

            return parseJobs(Jsoup.parseBodyFragment(html));
        } catch (Exception e) {
            log.error("ITDS Polska: AJAX page {} failed", page, e);
            return List.of();
        }
    }

    private List<JobPosting> parseJobs(Element root) {
        List<JobPosting> jobs = new ArrayList<>();
        var cards = root.select("[data-job-id]");
        for (Element card : cards) {
            JobPosting job = parseCard(card);
            if (job != null) jobs.add(job);
        }
        if (jobs.size() < cards.size()) {
            log.warn("ITDS Polska: parsed {}/{} cards (skipped {})", jobs.size(), cards.size(), cards.size() - jobs.size());
        }
        return jobs;
    }

    private JobPosting parseCard(Element card) {
        String dataId = card.attr("data-job-id").trim();
        if (dataId.isEmpty()) {
            log.debug("ITDS Polska: skipping card — missing data-job-id");
            return null;
        }

        Element titleLink = card.selectFirst("h3 a");
        if (titleLink == null) {
            log.debug("ITDS Polska: skipping card {} — no <h3 a> title link", dataId);
            return null;
        }
        String title = titleLink.text().trim();
        if (title.isEmpty()) {
            log.debug("ITDS Polska: skipping card {} — empty title", dataId);
            return null;
        }
        String url = titleLink.attr("href").trim();

        String salary = buildSalary(card);
        String skills = buildSkills(card);
        List<String> locations = buildLocations(card);

        JobPosting job = new JobPosting();
        job.setJobId("itds-" + dataId);
        job.setTitle(title);
        // ITDS is the recruitment agency; end-client only appears on the detail page.
        job.setCompany("ITDS");
        job.setLocations(locations);
        job.setUrl(url);
        job.setSource("ITDS Polska");
        job.setSalary(salary);
        job.setSkills(skills);
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }

    private String buildSalary(Element card) {
        Element amount = card.selectFirst("p.text-title-24.text-primary");
        if (amount == null) return null;
        String amt = amount.text().trim();
        if (amt.isEmpty()) return null;

        StringBuilder sb = new StringBuilder(amt);
        Element currency = card.selectFirst("p.text-title-16.text-primary");
        if (currency != null) {
            String c = currency.text().trim();
            if (!c.isEmpty()) sb.append(' ').append(c);
        }
        Element contract = card.selectFirst("p.text-12.text-text-secondary");
        if (contract != null) {
            String c = contract.text().trim();
            if (!c.isEmpty()) sb.append(' ').append(c);
        }
        return sb.toString();
    }

    private String buildSkills(Element card) {
        Elements chips = card.select("div.flex.flex-wrap > span.bg-background-secondary");
        if (chips.isEmpty()) chips = card.select("span.bg-background-secondary");
        String joined = chips.stream()
                .map(Element::text)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.joining(", "));
        return joined.isEmpty() ? null : joined;
    }

    private List<String> buildLocations(Element card) {
        Elements infoSpans = card.select("span.text-text-primary");
        String city = infoSpans.size() > 0 ? infoSpans.get(0).text().trim() : "";
        String workType = infoSpans.size() > 1 ? infoSpans.get(1).text().trim() : "";
        if (city.isEmpty() && workType.isEmpty()) return List.of();
        if (city.isEmpty()) return List.of(workType);
        if (workType.isEmpty()) return List.of(city);
        return List.of(city + " (" + workType + ")");
    }

    private static String extractNonce(String html) {
        Matcher m = NONCE_PATTERN.matcher(html);
        return m.find() ? m.group(1) : null;
    }

    private static int extractMaxPages(Document doc) {
        Element btn = doc.selectFirst("#load-more[data-max-pages]");
        if (btn == null) return 1;
        try {
            return Integer.parseInt(btn.attr("data-max-pages"));
        } catch (NumberFormatException e) {
            return 1;
        }
    }
}

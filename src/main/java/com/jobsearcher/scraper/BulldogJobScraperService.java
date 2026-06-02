package com.jobsearcher.scraper;

import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import org.jsoup.HttpStatusException;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Scraper for https://bulldogjob.pl — Polish IT job board.
 *
 * Fetches paginated server-rendered listing pages using Jsoup.
 * Each configured URL must end with "page," — the page number is appended:
 *   https://bulldogjob.pl/companies/jobs/page,1
 *   https://bulldogjob.pl/companies/jobs/s/skills,Java,Spring/page,1
 * Stops when a page returns no job cards or when the same IDs repeat (last page duplicated).
 *
 * Config entry (application.yml):
 *   scrapers.bulldogjob.enabled: true
 *   scrapers.bulldogjob.urls:
 *     - "https://bulldogjob.pl/companies/jobs/s/skills,Java,Spring/page,"
 */
@Service
public class BulldogJobScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(BulldogJobScraperService.class);

    private static final String BASE_URL   = "https://bulldogjob.pl";
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final int MAX_PAGES  = 50;
    private static final int TIMEOUT_MS = 30_000;

    private static final Pattern JOB_ID_PATTERN = Pattern.compile("/companies/jobs/(\\d+)-");

    private final JobSearcherProperties properties;

    public BulldogJobScraperService(JobSearcherProperties properties) {
        this.properties = properties;
    }

    @Override
    public String getName() { return "BulldogJob"; }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getBulldogjob();
        if (!config.isEnabled()) return List.of();

        List<String> baseUrls = config.getUrls().isEmpty()
                ? List.of(BASE_URL + "/companies/jobs/page,")
                : config.getUrls();

        List<JobPosting> all = new ArrayList<>();
        for (String baseUrl : baseUrls) {
            all.addAll(fetchAllPages(baseUrl));
        }
        log.info("BulldogJob: {} jobs total", all.size());
        return all;
    }

    private List<JobPosting> fetchAllPages(String basePageUrl) {
        List<JobPosting> all = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();

        for (int page = 1; page <= MAX_PAGES; page++) {
            List<JobPosting> batch = fetchPage(basePageUrl + page, page);
            if (batch.isEmpty()) break;

            boolean anyNew = false;
            for (JobPosting job : batch) {
                if (seenIds.add(job.getJobId())) {
                    all.add(job);
                    anyNew = true;
                }
            }
            // last page repeats the same cards
            if (!anyNew) break;
        }
        return all;
    }

    private List<JobPosting> fetchPage(String url, int pageNum) {
        try {
            Document doc = Jsoup.connect(url)
                    .userAgent(USER_AGENT)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "pl-PL,pl;q=0.9,en-US;q=0.8,en;q=0.7")
                    .header("Referer", BASE_URL + "/")
                    .timeout(TIMEOUT_MS)
                    .get();

            // Job cards are <a> elements whose class contains "JobListItem_item"
            Elements cards = doc.select("a[class*=JobListItem_item]");
            if (cards.isEmpty()) {
                log.debug("BulldogJob: page {} — no job cards (end of results or selector mismatch)", pageNum);
                return List.of();
            }

            List<JobPosting> jobs = new ArrayList<>();
            for (Element card : cards) {
                JobPosting job = parseCard(card);
                if (job != null) jobs.add(job);
            }
            if (jobs.size() < cards.size()) {
                log.warn("BulldogJob: page {} — parsed {}/{} cards (skipped {})",
                        pageNum, jobs.size(), cards.size(), cards.size() - jobs.size());
            } else {
                log.debug("BulldogJob: page {} — {} jobs", pageNum, jobs.size());
            }
            return jobs;

        } catch (HttpStatusException e) {
            log.warn("BulldogJob: page {} — HTTP {}: {}", pageNum, e.getStatusCode(), url);
            return List.of();
        } catch (IOException e) {
            log.warn("BulldogJob: page {} — fetch failed: {}", pageNum, e.getMessage());
            return List.of();
        }
    }

    private JobPosting parseCard(Element card) {
        String href = card.attr("href").trim();
        if (href.isEmpty()) return null;
        String url = href.startsWith("http") ? href : BASE_URL + href;

        Matcher m = JOB_ID_PATTERN.matcher(url);
        if (!m.find()) {
            log.debug("BulldogJob: skipping card — cannot extract numeric ID from {}", url);
            return null;
        }
        String id = m.group(1);

        Element h3 = card.selectFirst("h3");
        if (h3 == null) {
            log.debug("BulldogJob: skipping card {} — no <h3> title element", id);
            return null;
        }
        String title = h3.text().trim();
        if (title.isEmpty()) return null;

        // Company name comes from the logo <img alt="CompanyName">
        Element logoImg = card.selectFirst("img[alt]");
        String company = logoImg != null ? logoImg.attr("alt").trim() : null;
        if (company != null && company.isEmpty()) company = null;

        // Location, salary, skills via partial CSS class matching (Next.js CSS modules follow
        // the pattern ComponentName_localClass__hash — matching the local class word is stable)
        String locationRaw = firstText(card, "[class*=location]", "[class*=Location]", "[class*=city]", "[class*=City]");
        List<String> locations = LocationParser.parse(locationRaw);
        String salary   = extractSalary(card);
        String skills   = extractSkills(card);

        JobPosting job = new JobPosting();
        job.setJobId("bulldogjob-" + id);
        job.setTitle(title);
        job.setCompany(company);
        job.setLocations(locations);
        job.setUrl(url);
        job.setSource("BulldogJob");
        job.setSalary(salary);
        job.setSkills(skills);
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }

    /** Returns text of the first element matching any of the given CSS selectors, or null. */
    private String firstText(Element root, String... selectors) {
        for (String sel : selectors) {
            for (Element el : root.select(sel)) {
                String text = el.text().trim();
                if (!text.isEmpty()) return text;
            }
        }
        return null;
    }

    /** Finds a salary string by looking for an element whose own text contains "PLN" and a digit. */
    private String extractSalary(Element card) {
        for (Element el : card.getAllElements()) {
            String text = el.ownText().trim();
            if (text.contains("PLN") && text.matches(".*\\d.*")) {
                return text;
            }
        }
        return null;
    }

    /** Extracts skill tags from elements whose class name suggests skill/tag/tech content. */
    private String extractSkills(Element card) {
        Elements candidates = card.select(
                "[class*=skill],[class*=Skill],[class*=tag],[class*=Tag],[class*=tech],[class*=Tech]");
        String joined = candidates.stream()
                .map(Element::ownText)
                .map(String::trim)
                .filter(t -> !t.isEmpty() && t.length() < 40)
                .distinct()
                .collect(Collectors.joining(", "));
        return joined.isEmpty() ? null : joined;
    }
}

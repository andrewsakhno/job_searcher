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
import java.util.Optional;
import java.util.Set;

/**
 * Scraper for https://ingamejob.com — game industry job board.
 *
 * Fetches paginated server-rendered listing pages using Jsoup.
 * Pagination: base URL + ?page=N (or &page=N when URL already has query params).
 * Stops when a page returns no job cards or when the same IDs repeat.
 *
 * Config entry (application.yml):
 *   scrapers.ingamejob.enabled: true
 *   scrapers.ingamejob.urls:
 *     - "https://ingamejob.com/en/jobs"
 */
@Service
public class InGameJobScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(InGameJobScraperService.class);

    private static final String BASE_URL        = "https://ingamejob.com";
    private static final String DEFAULT_JOBS_URL = BASE_URL + "/en/jobs";
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final int MAX_PAGES  = 30;
    private static final int TIMEOUT_MS = 30_000;

    private final JobSearcherProperties properties;

    public InGameJobScraperService(JobSearcherProperties properties) {
        this.properties = properties;
    }

    @Override
    public String getName() {
        return "InGameJob";
    }

    @Override
    public boolean isRefreshAvailable() {
        return true;
    }

    /**
     * Listing pages (fetchJobs/parseCard) don't carry the job description, only card
     * summaries — description is fetched lazily here, on refresh/CV-match-scoring.
     */
    @Override
    public Optional<JobPosting> fetchSingleJob(String jobId, String url) {
        try {
            Document doc = Jsoup.connect(url)
                    .userAgent(USER_AGENT)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .timeout(TIMEOUT_MS)
                    .get();

            Element titleEl = doc.selectFirst("h1.text-success");
            if (titleEl == null) {
                log.warn("InGameJob refresh: no title found at {}", url);
                return Optional.empty();
            }
            String title = titleEl.text().trim();

            Element companyEl = doc.selectFirst("a.job-view-lead-position-box");
            String company = companyEl != null ? companyEl.text().trim() : null;

            String locationText = iconParentOwnText(doc, "la-map-marker");
            List<String> locations = locationText != null ? LocationParser.parse(locationText) : List.of();

            String salary = iconParentOwnText(doc, "la-money");
            if ("Negotiable".equalsIgnoreCase(salary)) salary = null;

            String level   = iconParentOwnText(doc, "la-area-chart");
            String empType = iconParentOwnText(doc, "la-briefcase");
            List<String> skillParts = new ArrayList<>();
            if (level   != null) skillParts.add(level);
            if (empType != null) skillParts.add(empType);
            String skills = skillParts.isEmpty() ? null : String.join(", ", skillParts);

            JobPosting job = new JobPosting();
            job.setJobId(jobId);
            job.setTitle(title);
            job.setCompany(company != null && !company.isEmpty() ? company : null);
            job.setLocations(locations);
            job.setUrl(url);
            job.setSource("InGameJob");
            job.setSalary(salary);
            job.setSkills(skills);
            job.setDescription(extractDescription(doc));
            job.setDiscoveredAt(LocalDateTime.now());
            job.setNotified(false);
            return Optional.of(job);

        } catch (HttpStatusException e) {
            log.warn("InGameJob refresh: HTTP {} for {}", e.getStatusCode(), url);
            return Optional.empty();
        } catch (IOException e) {
            log.warn("InGameJob refresh: fetch failed for {}: {}", url, e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * Concatenates every "job-view-single-section" block (About the Role, What are you
     * working on?, What kind of professional are we looking for?, etc.) into one
     * newline-separated description, keeping each section's heading if it has one.
     */
    private String extractDescription(Document doc) {
        Element container = doc.selectFirst("div.job-view-container");
        if (container == null) return null;

        List<String> parts = new ArrayList<>();
        for (Element section : container.select(".job-view-single-section")) {
            Element heading = section.selectFirst("h5");
            StringBuilder sb = new StringBuilder();
            if (heading != null) sb.append(heading.text().trim()).append('\n');
            for (Element child : section.children()) {
                if (child == heading) continue;
                String text = child.text().trim();
                if (!text.isEmpty()) sb.append(text).append('\n');
            }
            String part = sb.toString().trim();
            if (!part.isEmpty()) parts.add(part);
        }
        return parts.isEmpty() ? null : String.join("\n\n", parts);
    }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getIngamejob();
        if (!config.isEnabled()) return List.of();

        List<String> baseUrls = config.getUrls().isEmpty()
                ? List.of(DEFAULT_JOBS_URL)
                : config.getUrls();

        List<JobPosting> all = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        for (String baseUrl : baseUrls) {
            for (JobPosting job : fetchAllPages(baseUrl)) {
                if (seenIds.add(job.getJobId())) all.add(job);
            }
        }
        log.info("InGameJob: {} jobs total", all.size());
        return all;
    }

    private List<JobPosting> fetchAllPages(String baseUrl) {
        List<JobPosting> all = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();

        for (int page = 1; page <= MAX_PAGES; page++) {
            String url = baseUrl.contains("?") ? baseUrl + "&page=" + page : baseUrl + "?page=" + page;
            List<JobPosting> batch = fetchPage(url, page);
            if (batch.isEmpty()) break;

            boolean anyNew = false;
            for (JobPosting job : batch) {
                if (seenIds.add(job.getJobId())) {
                    all.add(job);
                    anyNew = true;
                }
            }
            if (!anyNew) break;
        }
        return all;
    }

    private List<JobPosting> fetchPage(String url, int pageNum) {
        try {
            Document doc = Jsoup.connect(url)
                    .userAgent(USER_AGENT)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .header("Referer", DEFAULT_JOBS_URL)
                    .timeout(TIMEOUT_MS)
                    .get();

            Elements cards = doc.select(".employer-job-listing-single, .job-listing-single");
            if (cards.isEmpty()) {
                log.debug("InGameJob: page {} — no job cards found (end of results or selector mismatch)", pageNum);
                return List.of();
            }

            List<JobPosting> jobs = new ArrayList<>();
            for (Element card : cards) {
                JobPosting job = parseCard(card);
                if (job != null) jobs.add(job);
            }
            if (jobs.size() < cards.size()) {
                log.warn("InGameJob: page {} — parsed {}/{} cards (skipped {})",
                        pageNum, jobs.size(), cards.size(), cards.size() - jobs.size());
            } else {
                log.debug("InGameJob: page {} — {} jobs", pageNum, jobs.size());
            }
            return jobs;

        } catch (HttpStatusException e) {
            log.warn("InGameJob: page {} — HTTP {}: {}", pageNum, e.getStatusCode(), url);
            return List.of();
        } catch (IOException e) {
            log.warn("InGameJob: page {} — fetch failed: {}", pageNum, e.getMessage());
            return List.of();
        }
    }

    private JobPosting parseCard(Element card) {
        // Title and URL from <h5><a href="/en/job/{slug}">{title}</a></h5>
        Element titleLink = card.selectFirst("h5 a");
        if (titleLink == null) {
            log.debug("InGameJob: skipping card — no title link");
            return null;
        }
        String title = titleLink.text().trim();
        String href  = titleLink.attr("href").trim();
        if (title.isEmpty() || href.isEmpty()) return null;

        // Slug is the last path segment of /en/job/{slug}
        String slug = href.replaceAll("^.*/job/", "").replaceAll("[?#].*$", "").trim();
        if (slug.isEmpty()) return null;

        String jobUrl = href.startsWith("http") ? href : BASE_URL + href;

        // Company: <p><strong><i class="la la-building-o"></i> {company}</strong></p>
        // Text node is directly inside <strong>, not inside <i>
        String company = null;
        Element buildingIcon = card.selectFirst("i[class*=la-building]");
        if (buildingIcon != null) {
            Element strong = buildingIcon.parent();
            if (strong != null) company = strong.ownText().trim();
        }

        // Location from <p><i class="la la-map-marker"></i> {location}</p>
        String locationText = iconParentOwnText(card, "la-map-marker");
        List<String> locations = locationText != null ? LocationParser.parse(locationText) : List.of();

        // Salary from <p><i class="la la-money"></i> {salary}</p>
        String salary = iconParentOwnText(card, "la-money");
        if ("Negotiable".equalsIgnoreCase(salary)) salary = null;

        // Experience level and employment type stored as skill tags
        String level   = iconParentOwnText(card, "la-area-chart");
        String empType = iconParentOwnText(card, "la-briefcase");
        List<String> skillParts = new ArrayList<>();
        if (level   != null) skillParts.add(level);
        if (empType != null) skillParts.add(empType);
        String skills = skillParts.isEmpty() ? null : String.join(", ", skillParts);

        JobPosting job = new JobPosting();
        job.setJobId("ingamejob-" + slug);
        job.setTitle(title);
        job.setCompany(company != null && !company.isEmpty() ? company : null);
        job.setLocations(locations);
        job.setUrl(jobUrl);
        job.setSource("InGameJob");
        job.setSalary(salary);
        job.setSkills(skills);
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }

    /**
     * Finds the first icon matching the class fragment, then returns ownText() of its parent
     * (direct text nodes of the parent, excluding text inside child elements).
     */
    private String iconParentOwnText(Element card, String iconClassFragment) {
        Element icon = card.selectFirst("i[class*=" + iconClassFragment + "]");
        if (icon == null) return null;
        Element parent = icon.parent();
        if (parent == null) return null;
        String text = parent.ownText().trim();
        return text.isEmpty() ? null : text;
    }
}

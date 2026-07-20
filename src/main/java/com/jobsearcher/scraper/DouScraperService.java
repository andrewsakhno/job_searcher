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
 * Scraper for https://dou.eu — developer-focused EU job board.
 *
 * Server-rendered HTML (Ruby on Rails + Hotwired Turbo).
 * Pagination: base URL + ?page=N.
 * Stops when no job cards found or IDs repeat across pages.
 *
 * Config entry (application.yml):
 *   scrapers.dou.enabled: true
 *   scrapers.dou.urls:
 *     - "https://dou.eu/jobs"
 *     - "https://dou.eu/jobs?categories%5B%5D=java"
 */
@Service
public class DouScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(DouScraperService.class);

    private static final String BASE_URL         = "https://dou.eu";
    private static final String DEFAULT_JOBS_URL = BASE_URL + "/jobs";
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final int MAX_PAGES  = 30;
    private static final int TIMEOUT_MS = 30_000;

    private final JobSearcherProperties properties;

    public DouScraperService(JobSearcherProperties properties) {
        this.properties = properties;
    }

    @Override
    public String getName() { return "DOU"; }

    @Override
    public boolean isRefreshAvailable() { return true; }

    @Override
    public Optional<JobPosting> fetchSingleJob(String jobId, String url) {
        try {
            Document doc = Jsoup.connect(url)
                    .userAgent(USER_AGENT)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .header("Referer", DEFAULT_JOBS_URL)
                    .timeout(TIMEOUT_MS)
                    .get();

            JobPosting job = new JobPosting();
            job.setJobId(jobId);
            job.setUrl(url);

            Element titleEl = doc.selectFirst("h1.job--title");
            job.setTitle(titleEl != null ? titleEl.text().trim() : null);

            Element subTitle = doc.selectFirst("div.company--sub-title");
            if (subTitle != null) {
                subTitle.select("img").remove();
                String locationText = subTitle.text().trim();
                if (!locationText.isEmpty()) {
                    List<String> locations = new ArrayList<>();
                    for (String part : locationText.split(",")) {
                        String token = part.trim();
                        if (!token.isEmpty()) locations.add(token);
                    }
                    job.setLocations(locations);
                }
            }

            Element descriptionEl = doc.selectFirst("div.company--description.job");
            job.setDescription(descriptionEl != null ? descriptionEl.html() : null);

            return Optional.of(job);
        } catch (IOException e) {
            log.warn("DOU: fetchSingleJob failed for {}: {}", url, e.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getDou();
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
        log.info("DOU: {} jobs total", all.size());
        return all;
    }

    private List<JobPosting> fetchAllPages(String baseUrl) {
        List<JobPosting> all = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();

        for (int page = 1; page <= MAX_PAGES; page++) {
            String url = page == 1 ? baseUrl
                    : (baseUrl.contains("?") ? baseUrl + "&page=" + page : baseUrl + "?page=" + page);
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

            Elements cards = doc.select("article.job-card");
            if (cards.isEmpty()) {
                log.debug("DOU: page {} — no job cards (end of results or selector mismatch)", pageNum);
                return List.of();
            }

            List<JobPosting> jobs = new ArrayList<>();
            for (Element card : cards) {
                JobPosting job = parseCard(card);
                if (job != null) jobs.add(job);
            }
            if (jobs.size() < cards.size()) {
                log.warn("DOU: page {} — parsed {}/{} cards (skipped {})",
                        pageNum, jobs.size(), cards.size(), cards.size() - jobs.size());
            } else {
                log.debug("DOU: page {} — {} jobs", pageNum, jobs.size());
            }
            return jobs;

        } catch (HttpStatusException e) {
            log.warn("DOU: page {} — HTTP {}: {}", pageNum, e.getStatusCode(), url);
            return List.of();
        } catch (IOException e) {
            log.warn("DOU: page {} — fetch failed: {}", pageNum, e.getMessage());
            return List.of();
        }
    }

    private JobPosting parseCard(Element card) {
        // Title and ID from <h2 class="card__title"><a href="/jobs/{id}">Title</a></h2>
        Element titleLink = card.selectFirst("h2.card__title a");
        if (titleLink == null) {
            log.debug("DOU: skipping card — no title link");
            return null;
        }
        String title = titleLink.text().trim();
        String href  = titleLink.attr("href").trim();
        if (title.isEmpty() || href.isEmpty()) return null;

        String id = href.replaceAll("^.*/jobs/", "").replaceAll("[/?#].*$", "").trim();
        if (id.isEmpty()) return null;

        String jobUrl = href.startsWith("http") ? href : BASE_URL + href;

        // Company from <a href="/companies/{slug}">Company Name</a>
        Element companyLink = card.selectFirst("a[href*=\"/companies/\"]");
        String company = companyLink != null ? companyLink.text().trim() : null;
        if (company != null && company.isEmpty()) company = null;

        // Tag buttons: category tags → skills; remote tag → location "Remote"
        Elements tagLinks = card.select("div.tag_btn a");
        List<String> skillTags = new ArrayList<>();
        boolean remote = false;
        for (Element tag : tagLinks) {
            String tagHref = tag.attr("href");
            String tagText = tag.text().trim();
            if (tagText.isEmpty()) continue;
            if (tagHref.contains("remote")) {
                remote = true;
            } else if (tagHref.contains("categories")) {
                skillTags.add(tagText);
            }
        }
        List<String> locations = remote ? List.of("Remote") : List.of();
        String skills = skillTags.isEmpty() ? null : String.join(", ", skillTags);

        JobPosting job = new JobPosting();
        job.setJobId("dou-" + id);
        job.setTitle(title);
        job.setCompany(company);
        job.setLocations(locations);
        job.setUrl(jobUrl);
        job.setSource("DOU");
        job.setSkills(skills);
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }
}

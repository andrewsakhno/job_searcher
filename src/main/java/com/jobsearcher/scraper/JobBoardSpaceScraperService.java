package com.jobsearcher.scraper;

import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.options.LoadState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Scraper for https://jobboard.space — Polish general job board.
 *
 * The site is a Vite React SPA backed by Firebase Firestore (no SSR), so static HTML scraping
 * returns an empty shell. Uses Playwright headless Chromium to execute the JavaScript, let
 * Firebase load the listings, then extract data from the live DOM.
 *
 * Job cards render as <article> elements with onClick → React Router navigate() — there are no
 * <a href> links on the listing page. We click each card, capture the resulting URL (which
 * contains the Firestore UUID), then go back. Firebase caches Firestore results in memory so
 * goBack() re-renders the listing quickly without a network round-trip.
 *
 * Config entry (application.yml):
 *   scrapers.jobboardspace.enabled: true
 *   scrapers.jobboardspace.urls:
 *     - "https://jobboard.space/jobs"
 */
@Service
public class JobBoardSpaceScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(JobBoardSpaceScraperService.class);

    private static final String BASE_URL         = "https://jobboard.space";
    private static final String DEFAULT_JOBS_URL = BASE_URL + "/jobs";
    private static final int    LOAD_TIMEOUT_MS  = 35_000;
    private static final int    SCROLL_ROUNDS    = 4;
    private static final int    NAV_TIMEOUT_MS   = 6_000;

    private static final Pattern SALARY_PATTERN = Pattern.compile(
            "(\\d[\\d\\s]*\\d)\\s*[–\\-]\\s*(\\d[\\d\\s]*\\d)\\s*(PLN|EUR|USD)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "/jobs/oferta/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})");

    private static final Set<String> KNOWN_LABELS = Set.of(
            "b2b", "uop", "uoz", "umowa o pracę", "umowa zlecenie",
            "internship", "staz", "staż",
            "junior", "mid", "regular", "senior", "lead", "manager", "expert",
            "remote", "hybrid", "office",
            "zdalnie", "hybrydowo", "stacjonarnie",
            "pełny etat", "part-time", "pół etatu",
            "aplikuj", "apply", "szczegóły", "details", "więcej", "more"
    );

    private final JobSearcherProperties properties;

    public JobBoardSpaceScraperService(JobSearcherProperties properties) {
        this.properties = properties;
    }

    @Override
    public String getName() { return "JobBoard.Space"; }

    @Override
    public boolean isRefreshAvailable() { return true; }

    /**
     * Launches its own headless Playwright instance to render one job's page directly by URL
     * (the listing scrape never visits detail pages — it clicks cards and only reads the
     * resulting URL — so there's no verified DOM selector for the description container on this
     * SPA). Reuses {@link #parseCard}'s line-based heuristic for the header fields, then treats
     * whatever text follows the header block as the description.
     */
    @Override
    public Optional<JobPosting> fetchSingleJob(String jobId, String url) {
        try (Playwright playwright = Playwright.create()) {
            Browser browser = playwright.chromium().launch(
                    new BrowserType.LaunchOptions()
                            .setHeadless(true)
                            .setArgs(List.of(
                                    "--no-sandbox",
                                    "--disable-setuid-sandbox",
                                    "--disable-dev-shm-usage",
                                    "--disable-blink-features=AutomationControlled"
                            )));

            BrowserContext context = browser.newContext(
                    new Browser.NewContextOptions()
                            .setUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
                                    "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"));

            Page page = context.newPage();
            try {
                page.navigate(url, new Page.NavigateOptions().setTimeout(LOAD_TIMEOUT_MS));
                try {
                    page.waitForLoadState(LoadState.NETWORKIDLE,
                            new Page.WaitForLoadStateOptions().setTimeout(LOAD_TIMEOUT_MS));
                } catch (Exception ex) {
                    log.warn("JobBoard.Space: fetchSingleJob {} — networkidle timed out — continuing anyway", jobId);
                }

                String bodyText;
                try {
                    bodyText = (String) page.evaluate("() => document.body.innerText");
                } catch (Exception ex) {
                    log.warn("JobBoard.Space: fetchSingleJob {} — could not read body text: {}", jobId, ex.getMessage());
                    return Optional.empty();
                }

                return Optional.ofNullable(parseDetail(jobId, url, bodyText));
            } finally {
                page.close();
            }

        } catch (Exception e) {
            log.warn("JobBoard.Space: fetchSingleJob {} — failed: {}", jobId, e.getMessage());
            return Optional.empty();
        }
    }

    private JobPosting parseDetail(String jobId, String url, String rawText) {
        if (rawText == null) return null;

        List<String> lines = new ArrayList<>();
        for (String line : rawText.split("\n")) {
            String t = line.strip();
            if (!t.isBlank()) lines.add(t);
        }
        if (lines.isEmpty()) return null;

        String title = lines.get(0);
        String company = null;
        List<String> locations = new ArrayList<>();
        String salary = null;
        List<String> skills = new ArrayList<>();
        int descStart = lines.size();

        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i);

            if (salary == null) {
                Matcher m = SALARY_PATTERN.matcher(line);
                if (m.find()) {
                    String from = m.group(1).replaceAll("\\s+", "");
                    String to   = m.group(2).replaceAll("\\s+", "");
                    String cur  = m.group(3).toUpperCase();
                    salary = from + "–" + to + " " + cur;
                    descStart = i + 1;
                    continue;
                }
            }

            // Subtitle from the React card component: "{companyName} - {city} - {workMode}"
            if (company == null && line.contains(" - ")) {
                String[] parts = line.split(" - ", 3);
                company = parts[0].strip();
                if (parts.length > 1 && !parts[1].isBlank()) locations.add(parts[1].strip());
                if (parts.length > 2) {
                    String wm = parts[2].strip().toLowerCase();
                    if (wm.startsWith("remote") || wm.startsWith("zdal"))
                        locations.add("Remote");
                    else if (wm.startsWith("hybrid") || wm.startsWith("hybr"))
                        locations.add("Hybrid");
                }
                descStart = i + 1;
                continue;
            }

            if (KNOWN_LABELS.contains(line.toLowerCase())) {
                descStart = i + 1;
                continue;
            }

            // Short badge-like lines near the top are likely skill/technology tags, not description text
            if (line.length() <= 40 && i < 15) {
                skills.add(line);
                descStart = i + 1;
                continue;
            }

            // First line that isn't a header badge — description begins here
            descStart = i;
            break;
        }

        String description = descStart < lines.size()
                ? String.join("\n", lines.subList(descStart, lines.size()))
                : null;
        if (description != null && description.isBlank()) description = null;

        JobPosting job = new JobPosting();
        job.setJobId(jobId);
        job.setTitle(title);
        job.setCompany(company != null && !company.isBlank() ? company : null);
        job.setLocations(locations);
        job.setUrl(url);
        job.setSource("JobBoard.Space");
        job.setSalary(salary);
        job.setSkills(skills.isEmpty() ? null : String.join(", ", skills));
        job.setDescription(description);
        return job;
    }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getJobboardspace();
        if (!config.isEnabled()) return List.of();

        List<String> urls = config.getUrls().isEmpty()
                ? List.of(DEFAULT_JOBS_URL)
                : config.getUrls();

        try (Playwright playwright = Playwright.create()) {
            Browser browser = playwright.chromium().launch(
                    new BrowserType.LaunchOptions()
                            .setHeadless(true)
                            .setArgs(List.of(
                                    "--no-sandbox",
                                    "--disable-setuid-sandbox",
                                    "--disable-dev-shm-usage",
                                    "--disable-blink-features=AutomationControlled"
                            )));

            BrowserContext context = browser.newContext(
                    new Browser.NewContextOptions()
                            .setUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
                                    "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"));

            List<JobPosting> all = new ArrayList<>();
            Set<String> seenIds = new HashSet<>();
            for (String url : urls) {
                for (JobPosting job : scrapeUrl(context, url)) {
                    if (seenIds.add(job.getJobId())) all.add(job);
                }
            }
            log.info("JobBoard.Space: {} jobs total", all.size());
            return all;

        } catch (Exception e) {
            log.error("JobBoard.Space: scrape failed — {}", e.getMessage(), e);
            return List.of();
        }
    }

    private List<JobPosting> scrapeUrl(BrowserContext context, String jobsUrl) {
        Page page = context.newPage();
        try {
            log.info("JobBoard.Space: navigating to {}", jobsUrl);
            page.navigate(jobsUrl, new Page.NavigateOptions().setTimeout(LOAD_TIMEOUT_MS));

            // Let Firebase Firestore finish loading jobs
            try {
                page.waitForLoadState(LoadState.NETWORKIDLE,
                        new Page.WaitForLoadStateOptions().setTimeout(LOAD_TIMEOUT_MS));
            } catch (Exception ex) {
                log.warn("JobBoard.Space: networkidle timed out — continuing anyway");
            }
            log.info("JobBoard.Space: page settled — title: «{}»", page.title());

            // Scroll to trigger any lazy-loaded additional cards
            for (int i = 0; i < SCROLL_ROUNDS; i++) {
                page.evaluate("window.scrollTo(0, document.body.scrollHeight)");
                page.waitForTimeout(500);
            }

            // Wait for at least one job card
            int articleCount;
            try {
                page.waitForSelector("article",
                        new Page.WaitForSelectorOptions().setTimeout(LOAD_TIMEOUT_MS));
                articleCount = page.locator("article").count();
            } catch (Exception ex) {
                String snippet = ((String) page.evaluate("() => document.body.innerText"))
                        .replaceAll("\\s+", " ").strip();
                log.warn("JobBoard.Space: no <article> elements on {} — body(500): {}",
                        jobsUrl, snippet.substring(0, Math.min(500, snippet.length())));
                return List.of();
            }
            log.info("JobBoard.Space: {} job cards found", articleCount);

            // Click each article card to trigger React Router navigate(), capture the resulting URL,
            // then goBack(). Firebase's in-memory cache makes goBack() re-render the listing fast.
            List<Map<String, String>> collected = new ArrayList<>();
            for (int i = 0; i < articleCount; i++) {
                Locator article = page.locator("article").nth(i);

                String text;
                try {
                    text = article.innerText();
                } catch (Exception ex) {
                    log.debug("JobBoard.Space: article #{}: innerText failed — {}", i, ex.getMessage());
                    continue;
                }

                try {
                    article.click();
                    page.waitForURL("**/jobs/oferta/**",
                            new Page.WaitForURLOptions().setTimeout(NAV_TIMEOUT_MS));
                } catch (Exception ex) {
                    log.debug("JobBoard.Space: article #{} click didn't navigate to /jobs/oferta/ — {}",
                            i, ex.getMessage());
                    if (!page.url().startsWith(jobsUrl)) {
                        page.navigate(jobsUrl, new Page.NavigateOptions().setTimeout(LOAD_TIMEOUT_MS));
                        safeWaitForArticle(page);
                    }
                    continue;
                }

                String jobUrl = page.url();
                log.debug("JobBoard.Space: article #{} → {}", i, jobUrl);
                collected.add(Map.of("url", jobUrl, "text", text));

                page.goBack();
                if (!safeWaitForArticle(page)) {
                    log.warn("JobBoard.Space: listing didn't recover after goBack on article #{} — stopping", i);
                    break;
                }
            }

            List<JobPosting> jobs = new ArrayList<>();
            Set<String> seenIds = new HashSet<>();
            for (Map<String, String> item : collected) {
                JobPosting job = parseCard(item.get("url"), item.get("text"));
                if (job != null && seenIds.add(job.getJobId())) jobs.add(job);
            }
            log.info("JobBoard.Space: {} jobs parsed from {}", jobs.size(), jobsUrl);
            return jobs;

        } finally {
            page.close();
        }
    }

    private boolean safeWaitForArticle(Page page) {
        try {
            page.waitForSelector("article",
                    new Page.WaitForSelectorOptions().setTimeout(15_000));
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    private JobPosting parseCard(String href, String rawText) {
        if (href == null || href.isBlank()) return null;

        Matcher uuidMatcher = UUID_PATTERN.matcher(href);
        if (!uuidMatcher.find()) {
            log.debug("JobBoard.Space: no UUID in URL: {}", href);
            return null;
        }
        String uuid = uuidMatcher.group(1);

        List<String> lines = new ArrayList<>();
        for (String line : rawText.split("\n")) {
            String t = line.strip();
            if (!t.isBlank()) lines.add(t);
        }

        String title   = lines.isEmpty() ? "" : lines.get(0);
        String company = null;
        List<String> locations = new ArrayList<>();
        String salary = null;
        List<String> skills = new ArrayList<>();

        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i);

            if (salary == null) {
                Matcher m = SALARY_PATTERN.matcher(line);
                if (m.find()) {
                    String from = m.group(1).replaceAll("\\s+", "");
                    String to   = m.group(2).replaceAll("\\s+", "");
                    String cur  = m.group(3).toUpperCase();
                    salary = from + "–" + to + " " + cur;
                    continue;
                }
            }

            // Subtitle from the React card component: "{companyName} - {city} - {workMode}"
            if (company == null && line.contains(" - ")) {
                String[] parts = line.split(" - ", 3);
                company = parts[0].strip();
                if (parts.length > 1 && !parts[1].isBlank()) locations.add(parts[1].strip());
                if (parts.length > 2) {
                    String wm = parts[2].strip().toLowerCase();
                    if (wm.startsWith("remote") || wm.startsWith("zdal"))
                        locations.add("Remote");
                    else if (wm.startsWith("hybrid") || wm.startsWith("hybr"))
                        locations.add("Hybrid");
                }
                continue;
            }

            if (KNOWN_LABELS.contains(line.toLowerCase())) continue;

            // Short badge-like text is likely a skill or technology tag
            if (line.length() <= 40) skills.add(line);
        }

        String url = href.startsWith("http") ? href : BASE_URL + href;

        JobPosting job = new JobPosting();
        job.setJobId("jobboardspace-" + uuid);
        job.setTitle(title);
        job.setCompany(company != null && !company.isBlank() ? company : null);
        job.setLocations(locations);
        job.setUrl(url);
        job.setSource("JobBoard.Space");
        job.setSalary(salary);
        job.setSkills(skills.isEmpty() ? null : String.join(", ", skills));
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }
}

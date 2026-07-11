package com.jobsearcher.scraper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JsProperty;
import org.jsoup.Connection;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Scraper for https://www.indeed.com — general job board.
 *
 * Cookie lifecycle (priority order):
 *  1. js_properties key "scraper_cookie:indeed" — stored automatically after Playwright login,
 *     persists across restarts.
 *  2. scrapers.indeed.cookie in application.yml — manual override / initial seed.
 *  3. PlaywrightCookieService — opens a headed Chromium browser so the user can log in
 *     interactively; captured cookies are stored in js_properties for future runs.
 *
 * Auth failure detection: after each Jsoup fetch the final URL (post-redirect) is checked
 * for indeed auth indicators. A 403 response is also treated as auth failure.
 * On first auth failure per run: stale cookie is cleared, Playwright acquires a fresh one,
 * and the page is retried once. If the retry also fails, that URL is skipped.
 *
 * Pagination: ?start=N (PAGE_SIZE=10, MAX_PAGES=5). Indeed often blocks page 2+ without
 * a valid session cookie, so multiple search URLs are recommended for coverage.
 *
 * Config:
 *   scrapers.indeed.enabled: true
 *   scrapers.indeed.cookie: "CTK=…; JSESSIONID=…"   # optional manual seed
 *   scrapers.indeed.urls:
 *     - "https://www.indeed.com/jobs?q=java+developer&l=Poland"
 */
@Service
public class IndeedScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(IndeedScraperService.class);

    static final String COOKIE_KEY = "scraper_cookie:indeed";

    private static final String BASE_URL   = "https://www.indeed.com";
    private static final String LOGIN_URL  = BASE_URL + "/account/login";
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final int PAGE_SIZE  = 10;
    private static final int MAX_PAGES  = 5;
    private static final int TIMEOUT_MS = 30_000;

    private static final Pattern JK_PATTERN = Pattern.compile("[?&]jk=([a-zA-Z0-9]+)");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Thrown internally to signal an auth-wall/redirect/403 so {@link #fetchSingleJob} can retry once with a fresh cookie. */
    private static final class AuthFailure extends RuntimeException {}

    private final JobSearcherProperties     properties;
    private final JsPropertyManager         jsPropertyManager;
    private final PlaywrightCookieService   playwrightCookieService;

    public IndeedScraperService(JobSearcherProperties properties,
                                JsPropertyManager jsPropertyManager,
                                PlaywrightCookieService playwrightCookieService) {
        this.properties             = properties;
        this.jsPropertyManager      = jsPropertyManager;
        this.playwrightCookieService = playwrightCookieService;
    }

    @Override
    public String getName() { return "Indeed"; }

    @Override
    public boolean isRefreshAvailable() { return true; }

    /**
     * Reuses the same cookie/Playwright-auth-refresh flow as {@link #fetchAllPages} — the
     * /viewjob detail endpoint sits behind the same session check as the listing pages, so a
     * single-job refresh needs the same retry-once-with-a-fresh-cookie handling.
     */
    @Override
    public Optional<JobPosting> fetchSingleJob(String jobId, String url) {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getIndeed();
        String cookie = loadCookie(config);
        if (cookie == null) {
            cookie = acquireViaPlaywright();
            if (cookie != null) saveCookie(cookie);
        }

        try {
            return Optional.ofNullable(fetchDetail(jobId, url, cookie));
        } catch (AuthFailure af) {
            log.warn("Indeed: fetchSingleJob {} — auth failure, refreshing cookie via Playwright", jobId);
            clearCookie();
            String freshCookie = acquireViaPlaywright();
            if (freshCookie == null) return Optional.empty();
            saveCookie(freshCookie);
            try {
                return Optional.ofNullable(fetchDetail(jobId, url, freshCookie));
            } catch (AuthFailure again) {
                log.warn("Indeed: fetchSingleJob {} — auth failure persists after cookie refresh", jobId);
                return Optional.empty();
            }
        }
    }

    /** @throws AuthFailure on an auth redirect, an auth/challenge wall in the HTML, or HTTP 403 — caller retries once with a fresh cookie. */
    private JobPosting fetchDetail(String jobId, String url, String cookie) {
        try {
            Connection conn = Jsoup.connect(url)
                    .userAgent(USER_AGENT)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .header("Referer", BASE_URL)
                    .timeout(TIMEOUT_MS);
            if (cookie != null && !cookie.isBlank()) conn = conn.header("Cookie", cookie);

            Connection.Response response = conn.execute();
            String finalUrl = response.url().toString();
            if (isAuthUrl(finalUrl)) {
                log.warn("Indeed: fetchSingleJob {} — auth redirect detected (url={})", jobId, finalUrl);
                throw new AuthFailure();
            }

            Document doc = response.parse();
            JsonNode jobPosting = findJobPostingLd(doc);

            String title = textOrNull(doc.selectFirst(
                    "h1.jobsearch-JobInfoHeader-title, [data-testid=jobsearch-JobInfoHeader-title]"));
            if (title == null && jobPosting != null) title = jobPosting.path("title").asText(null);

            if (title == null || title.isEmpty()) {
                String bodyText = doc.body() != null ? doc.body().text().toLowerCase() : "";
                if (bodyText.contains("sign in") || bodyText.contains("log in")
                        || bodyText.contains("additional verification") || bodyText.contains("captcha")) {
                    log.warn("Indeed: fetchSingleJob {} — auth/challenge wall in HTML (no redirect)", jobId);
                    throw new AuthFailure();
                }
                log.warn("Indeed: fetchSingleJob {} — no title found (selector mismatch?)", jobId);
                return null;
            }

            String company = textOrNull(doc.selectFirst(
                    "[data-testid=inlineHeader-companyName], [data-company-name=true]"));
            if (company == null && jobPosting != null) company = jobPosting.path("hiringOrganization").path("name").asText(null);

            String description = null;
            Element descEl = doc.selectFirst("#jobDescriptionText");
            if (descEl != null) description = descEl.html();
            if (description == null && jobPosting != null) description = jobPosting.path("description").asText(null);

            List<String> locations = List.of();
            if (jobPosting != null) {
                JsonNode address = jobPosting.path("jobLocation").path("address");
                String city   = address.path("addressLocality").asText("").trim();
                String region = address.path("addressRegion").asText("").trim();
                if (!city.isBlank()) locations = List.of(!region.isBlank() ? city + ", " + region : city);
            }

            String salary = textOrNull(doc.selectFirst("[class*=salary-snippet], [data-testid*=salary]"));

            JobPosting job = new JobPosting();
            job.setJobId(jobId);
            job.setTitle(title);
            job.setCompany(company);
            job.setLocations(locations);
            job.setUrl(url);
            job.setSource("Indeed");
            job.setSalary(salary);
            job.setDescription(description);
            return job;

        } catch (HttpStatusException e) {
            if (e.getStatusCode() == 403) {
                log.warn("Indeed: fetchSingleJob {} — 403 Forbidden (cookie likely invalid)", jobId);
                throw new AuthFailure();
            }
            log.warn("Indeed: fetchSingleJob {} — HTTP {}: {}", jobId, e.getStatusCode(), url);
            return null;
        } catch (IOException e) {
            log.warn("Indeed: fetchSingleJob {} — fetch failed: {}", jobId, e.getMessage());
            return null;
        }
    }

    /** Finds the {@code JobPosting} object among the page's JSON-LD script tags (Indeed embeds one on real detail pages, not on auth/challenge walls). */
    private JsonNode findJobPostingLd(Document doc) {
        for (Element script : doc.select("script[type=application/ld+json]")) {
            try {
                JsonNode root = MAPPER.readTree(script.data());
                if (root.isArray()) {
                    for (JsonNode node : root) {
                        if ("JobPosting".equals(node.path("@type").asText())) return node;
                    }
                } else if ("JobPosting".equals(root.path("@type").asText())) {
                    return root;
                }
            } catch (Exception ignored) {
                // not valid/relevant JSON-LD — try the next script tag
            }
        }
        return null;
    }

    private static String textOrNull(Element el) {
        if (el == null) return null;
        String text = el.text().trim();
        return text.isEmpty() ? null : text;
    }

    // ── Entry point ─────────────────────────────────────────────────────────

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getIndeed();
        if (!config.isEnabled()) return List.of();
        if (config.getUrls().isEmpty()) {
            log.warn("Indeed: no URLs configured — skipping");
            return List.of();
        }

        // Resolve cookie: DB → config → Playwright
        String initialCookie = loadCookie(config);
        if (initialCookie == null) {
            log.warn("Indeed: no cookie available — launching Playwright for initial login");
            initialCookie = acquireViaPlaywright();
            if (initialCookie != null) saveCookie(initialCookie);
        }

        CookieHolder holder = new CookieHolder(initialCookie);
        List<JobPosting> all = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        for (String baseUrl : config.getUrls()) {
            for (JobPosting job : fetchAllPages(baseUrl, holder)) {
                if (seenIds.add(job.getJobId())) all.add(job);
            }
        }
        log.info("Indeed: {} jobs total", all.size());
        return all;
    }

    // ── Cookie lifecycle ────────────────────────────────────────────────────

    /** Priority: js_properties → application.yml → null */
    private String loadCookie(JobSearcherProperties.ScraperConfig config) {
        String stored = jsPropertyManager.findById(COOKIE_KEY)
                .map(JsProperty::getValue)
                .filter(v -> v != null && !v.isBlank())
                .orElse(null);
        if (stored != null) {
            log.debug("Indeed: loaded cookie from js_properties");
            return stored;
        }
        String configured = config.getCookie();
        if (configured != null && !configured.isBlank()) {
            log.info("Indeed: using cookie from application.yml");
            return configured;
        }
        return null;
    }

    private void saveCookie(String cookie) {
        jsPropertyManager.save(new JsProperty(COOKIE_KEY, cookie));
        log.info("Indeed: cookie saved to js_properties (key: {})", COOKIE_KEY);
    }

    /** Clears the stored cookie by writing an empty value (signals "needs refresh"). */
    private void clearCookie() {
        jsPropertyManager.save(new JsProperty(COOKIE_KEY, ""));
        log.info("Indeed: stale cookie cleared from js_properties");
    }

    private String acquireViaPlaywright() {
        return playwrightCookieService.acquireCookie(
                "Indeed",
                LOGIN_URL,
                url -> !url.contains("/login") && !url.contains("/auth")
                        && !url.contains("secure.indeed.com"));
    }

    // ── Pagination ──────────────────────────────────────────────────────────

    private List<JobPosting> fetchAllPages(String baseUrl, CookieHolder holder) {
        List<JobPosting> all    = new ArrayList<>();
        Set<String>      seenIds = new HashSet<>();
        boolean          cookieRefreshed = false;

        for (int page = 0; page < MAX_PAGES; page++) {
            int    start = page * PAGE_SIZE;
            String url   = start == 0 ? baseUrl
                    : (baseUrl.contains("?") ? baseUrl + "&start=" + start
                                             : baseUrl + "?start=" + start);

            List<JobPosting> batch = fetchPage(url, page + 1, holder.cookie);

            if (batch == null) { // auth failure
                if (cookieRefreshed) {
                    log.warn("Indeed: auth failure persists after cookie refresh — stopping {}", baseUrl);
                    break;
                }
                log.warn("Indeed: auth failure on page {} — refreshing cookie via Playwright", page + 1);
                clearCookie();
                holder.cookie = acquireViaPlaywright();
                cookieRefreshed = true;
                if (holder.cookie != null) {
                    saveCookie(holder.cookie);
                    batch = fetchPage(url, page + 1, holder.cookie); // one retry with fresh cookie
                }
                if (batch == null || batch.isEmpty()) break;
            }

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

    /**
     * Fetches one page and parses job cards.
     * Returns {@code null} on auth failure, {@code List.of()} on no results, or a non-empty list.
     */
    private List<JobPosting> fetchPage(String url, int pageNum, String cookie) {
        try {
            Connection conn = Jsoup.connect(url)
                    .userAgent(USER_AGENT)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .header("Referer", BASE_URL)
                    .timeout(TIMEOUT_MS);
            if (cookie != null && !cookie.isBlank()) {
                conn = conn.header("Cookie", cookie);
            }

            Connection.Response response = conn.execute();
            String finalUrl = response.url().toString();
            if (isAuthUrl(finalUrl)) {
                log.warn("Indeed: page {} — auth redirect detected (url={})", pageNum, finalUrl);
                return null;
            }

            Document doc   = response.parse();
            Elements cards = doc.select("div[data-jk]");
            if (cards.isEmpty()) cards = doc.select("div.job_seen_beacon, div.jobsearch-SerpJobCard");

            if (cards.isEmpty()) {
                // Rendered auth wall without redirect (e.g. inline login prompt)
                String bodyText = doc.body() != null ? doc.body().text().toLowerCase() : "";
                if (bodyText.contains("sign in") || bodyText.contains("log in")) {
                    log.warn("Indeed: page {} — auth wall in HTML (no redirect)", pageNum);
                    return null;
                }
                log.debug("Indeed: page {} — no job cards (end of results or selector mismatch)", pageNum);
                return List.of();
            }

            List<JobPosting> jobs = new ArrayList<>();
            for (Element card : cards) {
                JobPosting job = parseCard(card);
                if (job != null) jobs.add(job);
            }
            if (jobs.size() < cards.size()) {
                log.warn("Indeed: page {} — parsed {}/{} cards (skipped {})",
                        pageNum, jobs.size(), cards.size(), cards.size() - jobs.size());
            } else {
                log.debug("Indeed: page {} — {} jobs", pageNum, jobs.size());
            }
            return jobs;

        } catch (HttpStatusException e) {
            if (e.getStatusCode() == 403) {
                log.warn("Indeed: page {} — 403 Forbidden (cookie likely invalid)", pageNum);
                return null;
            }
            log.warn("Indeed: page {} — HTTP {}: {}", pageNum, e.getStatusCode(), url);
            return List.of();
        } catch (IOException e) {
            log.warn("Indeed: page {} — fetch failed: {}", pageNum, e.getMessage());
            return List.of();
        }
    }

    private static boolean isAuthUrl(String url) {
        return url.contains("secure.indeed.com")
                || url.contains("/auth")
                || url.contains("/login");
    }

    // ── Card parsing ────────────────────────────────────────────────────────

    private JobPosting parseCard(Element card) {
        String jk = card.attr("data-jk").trim();
        if (jk.isEmpty()) {
            Element anchor = card.selectFirst("a[href*=\"jk=\"]");
            if (anchor != null) {
                Matcher m = JK_PATTERN.matcher(anchor.attr("href"));
                if (m.find()) jk = m.group(1);
            }
        }
        if (jk.isEmpty()) {
            log.debug("Indeed: skipping card — cannot extract job key");
            return null;
        }

        String title = null;
        Element titleSpan = card.selectFirst("h2.jobTitle a span, h2.jobTitle span");
        if (titleSpan != null) title = titleSpan.text().trim();
        if (title == null || title.isEmpty()) {
            Element h2 = card.selectFirst("h2");
            if (h2 != null) title = h2.text().trim();
        }
        if (title == null || title.isEmpty()) {
            log.debug("Indeed: skipping card jk={} — no title", jk);
            return null;
        }

        String company = null;
        Element companyEl = card.selectFirst("[data-testid=\"company-name\"], span.companyName, .company");
        if (companyEl != null) company = companyEl.text().trim();
        if (company != null && company.isEmpty()) company = null;

        String locationText = null;
        Element locationEl = card.selectFirst("[data-testid=\"text-location\"], div.companyLocation, .location");
        if (locationEl != null) locationText = locationEl.text().trim();
        List<String> locations = locationText != null && !locationText.isEmpty()
                ? LocationParser.parse(locationText) : List.of();

        String salary = null;
        Element salaryEl = card.selectFirst("[class*=salary-snippet], [data-testid*=salary]");
        if (salaryEl != null) {
            salary = salaryEl.text().trim();
            if (salary.isEmpty()) salary = null;
        }

        JobPosting job = new JobPosting();
        job.setJobId("indeed-" + jk);
        job.setTitle(title);
        job.setCompany(company);
        job.setLocations(locations);
        job.setUrl(BASE_URL + "/viewjob?jk=" + jk);
        job.setSource("Indeed");
        job.setSalary(salary);
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }

    // ── Inner helpers ───────────────────────────────────────────────────────

    /** Mutable cookie holder shared across pages within one URL's pagination loop. */
    private static final class CookieHolder {
        String cookie;
        CookieHolder(String cookie) { this.cookie = cookie; }
    }
}

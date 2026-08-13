package com.jobsearcher.scraper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JsProperty;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

/**
 * Scraper for https://theprotocol.it — a Polish IT job board (Grupa Pracuj, same family as
 * Pracuj.pl). Every server-rendered page embeds its React props in a
 * {@code <script id="__NEXT_DATA__">} JSON blob, so no HTML-scraping heuristics are needed for
 * the data itself — but the site sits behind Cloudflare's managed JS challenge, which a plain
 * Jsoup/curl request gets served instead of the real page even with a matching browser
 * User-Agent (confirmed live: {@code Cf-Mitigated: challenge}, "Just a moment..." interstitial,
 * while the exact same UA via curl passes — a TLS/HTTP client fingerprint check, not a header
 * check). A headed Playwright browser clears the challenge once; its cookies are then reused for
 * plain Jsoup requests for the rest of the run — same cookie-lifecycle idiom as
 * {@link IndeedScraperService}.
 *
 * <p>Listing pages ({@code /praca?pageNumber=N}, 50 offers/page, {@code pageProps.offersResponse})
 * already carry title/company/location/salary/technologies/a short teaser description, so
 * {@link #fetchJobs()} paginates that endpoint instead of the much heavier per-offer sitemap
 * crawl (~6-7k URLs) that a schema.org-only site like career.avito.com requires. The full
 * description (responsibilities/requirements/benefits) only lives on the detail page
 * ({@code pageProps.offer}), fetched lazily via {@link #fetchSingleJob}.
 *
 * Config entry (application.yml):
 *   scrapers.the-protocol-it.enabled: true
 *   scrapers.the-protocol-it.cookie: "..."   # optional manual seed, otherwise Playwright acquires one
 */
@Service
public class TheProtocolItScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(TheProtocolItScraperService.class);

    static final String COOKIE_KEY = "scraper_cookie:theprotocolit";

    private static final String LISTING_URL = "https://theprotocol.it/praca";
    private static final String DETAIL_BASE_URL = "https://theprotocol.it/praca/";
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final int TIMEOUT_MS = 30_000;
    private static final int MAX_PAGES = 200;
    private static final int CHALLENGE_WAIT_MS = 20_000;

    /** Detail pages carry no textual content in "about-us-gallery", so that section is dropped when building the description. */
    private static final String SKIPPED_TEXT_SECTION_TYPE = "about-us-gallery";

    /** Thrown internally to signal a Cloudflare challenge / HTTP 403 so callers retry once with a fresh cookie. */
    private static final class AuthFailure extends RuntimeException {}

    private final JobSearcherProperties properties;
    private final ObjectMapper objectMapper;
    private final JsPropertyManager jsPropertyManager;

    public TheProtocolItScraperService(JobSearcherProperties properties,
                                        ObjectMapper objectMapper,
                                        JsPropertyManager jsPropertyManager) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.jsPropertyManager = jsPropertyManager;
    }

    @Override
    public String getName() {
        return "TheProtocol.it";
    }

    @Override
    public boolean isRefreshAvailable() {
        return true;
    }

    @Override
    public boolean supportsUrl(String url) {
        return url != null && url.contains("theprotocol.it") && url.contains(",oferta,");
    }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getTheProtocolIt();
        if (!config.isEnabled()) return List.of();

        String cookie = loadCookie(config);
        if (cookie == null) {
            cookie = acquireViaPlaywright();
            if (cookie != null) saveCookie(cookie);
        }

        List<JobPosting> jobs = new ArrayList<>();
        int pageCount = 1;
        boolean cookieRefreshed = false;
        for (int page = 1; page <= Math.min(pageCount, MAX_PAGES); page++) {
            JsonNode offersResponse;
            try {
                offersResponse = fetchOffersResponse(page, cookie);
            } catch (AuthFailure af) {
                if (cookieRefreshed) {
                    log.warn("TheProtocol.it: challenge persists after cookie refresh — stopping at page {}", page);
                    break;
                }
                log.warn("TheProtocol.it: challenge on page {} — refreshing cookie via Playwright", page);
                clearCookie();
                cookie = acquireViaPlaywright();
                cookieRefreshed = true;
                if (cookie == null) break;
                saveCookie(cookie);
                try {
                    offersResponse = fetchOffersResponse(page, cookie);
                } catch (AuthFailure again) {
                    log.warn("TheProtocol.it: challenge persists after cookie refresh — stopping at page {}", page);
                    break;
                }
            }
            if (offersResponse == null) break;

            if (page == 1) {
                pageCount = Math.max(1, offersResponse.path("page").path("count").asInt(1));
            }

            JsonNode offers = offersResponse.path("offers");
            if (!offers.isArray() || offers.isEmpty()) break;

            for (JsonNode offer : offers) {
                JobPosting job = parseListingOffer(offer);
                if (job != null) jobs.add(job);
            }
        }
        log.info("TheProtocol.it: {} jobs", jobs.size());
        return jobs;
    }

    @Override
    public Optional<JobPosting> fetchSingleJob(String jobId, String url) {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getTheProtocolIt();
        String cookie = loadCookie(config);
        if (cookie == null) {
            cookie = acquireViaPlaywright();
            if (cookie != null) saveCookie(cookie);
        }

        try {
            return Optional.ofNullable(fetchDetail(jobId, url, cookie));
        } catch (AuthFailure af) {
            log.warn("TheProtocol.it: fetchSingleJob {} — challenge detected, refreshing cookie via Playwright", jobId);
            clearCookie();
            String freshCookie = acquireViaPlaywright();
            if (freshCookie == null) return Optional.empty();
            saveCookie(freshCookie);
            try {
                return Optional.ofNullable(fetchDetail(jobId, url, freshCookie));
            } catch (AuthFailure again) {
                log.warn("TheProtocol.it: fetchSingleJob {} — challenge persists after cookie refresh", jobId);
                return Optional.empty();
            }
        }
    }

    // ── listing page ────────────────────────────────────────────────────────

    /** @throws AuthFailure on HTTP 403 or a Cloudflare challenge interstitial. */
    private JsonNode fetchOffersResponse(int page, String cookie) {
        String url = LISTING_URL + "?pageNumber=" + page;
        try {
            Document doc = fetchDocument(url, cookie);
            return readNextData(doc).path("props").path("pageProps").path("offersResponse");
        } catch (AuthFailure af) {
            throw af;
        } catch (Exception e) {
            log.warn("TheProtocol.it: listing page {} fetch failed: {}", page, e.getMessage());
            return null;
        }
    }

    private JobPosting parseListingOffer(JsonNode offer) {
        String id = offer.path("id").asText("");
        if (id.isEmpty()) {
            log.debug("TheProtocol.it: skipping offer — missing id");
            return null;
        }

        String title = offer.path("title").asText("").trim();
        if (title.isEmpty()) {
            log.debug("TheProtocol.it: skipping offer {} — empty title", id);
            return null;
        }

        String offerUrlName = offer.path("offerUrlName").asText("");
        String url = offerUrlName.isEmpty() ? LISTING_URL : DETAIL_BASE_URL + offerUrlName;

        JobPosting job = new JobPosting();
        job.setJobId("theprotocolit-" + id);
        job.setTitle(title);
        job.setCompany(blankToNull(offer.path("employer").asText("")));
        job.setLocations(parseWorkplaces(offer.path("workplace"), "city"));
        job.setUrl(url);
        job.setSource(getName());
        job.setSalary(extractSalary(offer.path("typesOfContracts"), "currencySymbol", "kindName"));
        job.setSkills(extractListingSkills(offer.path("technologies")));
        job.setDescription(buildListingDescription(offer.path("aboutProject")));
        job.setPostedAtLabel(formatPostedAt(offer.path("publicationDateUtc").asText(null)));
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }

    // ── detail page ─────────────────────────────────────────────────────────

    /** @throws AuthFailure on HTTP 403 or a Cloudflare challenge interstitial. */
    private JobPosting fetchDetail(String jobId, String url, String cookie) {
        Document doc;
        try {
            doc = fetchDocument(url, cookie);
        } catch (AuthFailure af) {
            throw af;
        } catch (Exception e) {
            log.warn("TheProtocol.it: fetchSingleJob {} — fetch failed: {}", jobId, e.getMessage());
            return null;
        }

        JsonNode offer;
        try {
            offer = readNextData(doc).path("props").path("pageProps").path("offer");
        } catch (Exception e) {
            log.warn("TheProtocol.it: fetchSingleJob {} — no parseable data on {}", jobId, url);
            return null;
        }
        if (offer.isMissingNode() || offer.isNull()) {
            log.warn("TheProtocol.it: fetchSingleJob {} — no offer data on {}", jobId, url);
            return null;
        }

        JsonNode attributes = offer.path("attributes");
        String title = attributes.path("title").path("value").asText("").trim();
        if (title.isEmpty()) {
            log.warn("TheProtocol.it: fetchSingleJob {} — empty title", jobId);
            return null;
        }

        JobPosting job = new JobPosting();
        job.setJobId(jobId);
        job.setTitle(title);
        job.setCompany(blankToNull(attributes.path("employer").path("name").asText("")));
        job.setLocations(parseWorkplaces(attributes.path("workplaces"), "city"));
        job.setUrl(url);
        job.setSource(getName());
        job.setSalary(extractSalary(attributes.path("employment").path("typesOfContracts"),
                "currencyCode", "kindCode"));
        job.setSkills(extractDetailSkills(offer.path("technologies")));
        job.setDescription(buildDetailDescription(offer.path("textSections")));
        job.setPostedAtLabel(formatPostedAt(
                offer.path("publicationDetails").path("dateOfInitialPublicationUtc").asText(null)));
        return job;
    }

    // ── shared HTTP + cookie plumbing ───────────────────────────────────────

    /** @throws AuthFailure on HTTP 403 or a Cloudflare "Just a moment..." interstitial served with 200 OK. */
    private Document fetchDocument(String url, String cookie) throws Exception {
        Connection conn = Jsoup.connect(url)
                .userAgent(USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/webp,*/*;q=0.8")
                .header("Accept-Language", "pl-PL,pl;q=0.9,en-US;q=0.8,en;q=0.7")
                .timeout(TIMEOUT_MS)
                .ignoreHttpErrors(true);
        if (cookie != null && !cookie.isBlank()) conn = conn.header("Cookie", cookie);

        Connection.Response response = conn.execute();
        if (response.statusCode() == 403) throw new AuthFailure();

        Document doc = response.parse();
        if (doc.getElementById("__NEXT_DATA__") == null) {
            String title = doc.title();
            if (title != null && title.toLowerCase().contains("just a moment")) throw new AuthFailure();
        }
        return doc;
    }

    private JsonNode readNextData(Document doc) throws Exception {
        Element script = doc.getElementById("__NEXT_DATA__");
        if (script == null) throw new IllegalStateException("no __NEXT_DATA__ script tag found");
        return objectMapper.readTree(script.data());
    }

    /** Priority: js_properties → application.yml → null */
    private String loadCookie(JobSearcherProperties.ScraperConfig config) {
        String stored = jsPropertyManager.findById(COOKIE_KEY)
                .map(JsProperty::getValue)
                .filter(v -> v != null && !v.isBlank())
                .orElse(null);
        if (stored != null) {
            log.debug("TheProtocol.it: loaded cookie from js_properties");
            return stored;
        }
        String configured = config.getCookie();
        if (configured != null && !configured.isBlank()) {
            log.info("TheProtocol.it: using cookie from application.yml");
            return configured;
        }
        return null;
    }

    private void saveCookie(String cookie) {
        jsPropertyManager.save(new JsProperty(COOKIE_KEY, cookie));
        log.info("TheProtocol.it: cookie saved to js_properties (key: {})", COOKIE_KEY);
    }

    /** Clears the stored cookie by writing an empty value (signals "needs refresh"). */
    private void clearCookie() {
        jsPropertyManager.save(new JsProperty(COOKIE_KEY, ""));
        log.info("TheProtocol.it: stale cookie cleared from js_properties");
    }

    /**
     * Opens a headed Chromium browser at the listing page and waits for the page's own
     * {@code #__NEXT_DATA__} script to appear — Cloudflare's managed challenge auto-resolves
     * within a real (non-headless) browser without user interaction, then the page reloads
     * itself. Captures every cookie set during that navigation (including {@code cf_clearance}).
     */
    private String acquireViaPlaywright() {
        log.info("TheProtocol.it: launching headed browser to clear the Cloudflare challenge (timeout: {} ms)",
                CHALLENGE_WAIT_MS);
        try (Playwright playwright = Playwright.create()) {
            Browser browser = playwright.chromium().launch(new BrowserType.LaunchOptions()
                    .setHeadless(false)
                    .setArgs(List.of("--disable-blink-features=AutomationControlled")));
            BrowserContext context = browser.newContext(
                    new Browser.NewContextOptions().setUserAgent(USER_AGENT));
            Page page = context.newPage();
            page.addInitScript("Object.defineProperty(navigator, 'webdriver', {get: () => undefined})");

            page.navigate(LISTING_URL, new Page.NavigateOptions().setTimeout(TIMEOUT_MS));
            try {
                page.waitForSelector("#__NEXT_DATA__",
                        new Page.WaitForSelectorOptions().setTimeout(CHALLENGE_WAIT_MS));
            } catch (Exception e) {
                log.warn("TheProtocol.it: challenge did not clear within {} ms — capturing cookies anyway",
                        CHALLENGE_WAIT_MS);
            }

            int count = context.cookies().size();
            String cookieStr = context.cookies().stream()
                    .map(c -> c.name + "=" + c.value)
                    .collect(Collectors.joining("; "));
            browser.close();

            if (cookieStr.isBlank()) {
                log.warn("TheProtocol.it: Playwright captured no cookies");
                return null;
            }
            log.info("TheProtocol.it: {} cookie(s) captured", count);
            return cookieStr;
        } catch (Exception e) {
            log.error("TheProtocol.it: Playwright cookie acquisition failed: {}", e.getMessage());
            return null;
        }
    }

    // ── shared field-parsing helpers ────────────────────────────────────────

    private List<String> parseWorkplaces(JsonNode workplaces, String cityField) {
        List<String> cities = new ArrayList<>();
        if (workplaces.isArray()) {
            for (JsonNode wp : workplaces) {
                String city = wp.path(cityField).asText("").trim();
                if (!city.isEmpty()) cities.add(city);
            }
        }
        return cities;
    }

    /** typesOfContracts salary sub-objects use different field names on the listing vs. detail
     * payloads (currencySymbol/kindName vs. currencyCode/kindCode) — both are tried per call. */
    private String extractSalary(JsonNode typesOfContracts, String currencyField, String kindField) {
        if (!typesOfContracts.isArray()) return null;
        List<String> parts = new ArrayList<>();
        for (JsonNode contract : typesOfContracts) {
            JsonNode salary = contract.path("salary");
            if (salary.isMissingNode() || salary.isNull()) continue;

            String from = salary.path("from").asText("");
            String to = salary.path("to").asText("");
            String range = from.isEmpty() && to.isEmpty() ? ""
                    : from.equals(to) || from.isEmpty() ? to
                    : to.isEmpty() ? from
                    : from + "-" + to;
            if (range.isEmpty()) continue;

            String currency = salary.path(currencyField).asText("").trim();
            String unit = salary.path("timeUnit").path("shortForm").asText("").trim();
            String kind = salary.path(kindField).asText("").trim();

            StringBuilder sb = new StringBuilder(range);
            if (!currency.isEmpty()) sb.append(' ').append(currency);
            if (!unit.isEmpty()) sb.append('/').append(unit);
            if (!kind.isEmpty()) sb.append(" (").append(kind).append(')');
            parts.add(sb.toString());
        }
        return parts.isEmpty() ? null : String.join(" | ", parts);
    }

    private String extractListingSkills(JsonNode technologies) {
        if (!technologies.isArray()) return null;
        List<String> names = StreamSupport.stream(technologies.spliterator(), false)
                .map(JsonNode::asText)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
        return names.isEmpty() ? null : String.join(",", names);
    }

    private String extractDetailSkills(JsonNode technologies) {
        List<String> names = new ArrayList<>();
        for (String group : new String[]{"expected", "optional"}) {
            JsonNode items = technologies.path(group);
            if (!items.isArray()) continue;
            for (JsonNode item : items) {
                String name = item.path("name").asText("").trim();
                if (!name.isEmpty()) names.add(name);
            }
        }
        return names.isEmpty() ? null : String.join(",", names);
    }

    private String buildListingDescription(JsonNode aboutProject) {
        if (!aboutProject.isArray()) return null;
        String text = StreamSupport.stream(aboutProject.spliterator(), false)
                .map(JsonNode::asText)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .reduce((a, b) -> a + "\n\n" + b)
                .orElse("");
        return text.isEmpty() ? null : text;
    }

    private String buildDetailDescription(JsonNode textSections) {
        if (!textSections.isArray()) return null;
        StringBuilder sb = new StringBuilder();
        for (JsonNode section : textSections) {
            if (SKIPPED_TEXT_SECTION_TYPE.equals(section.path("type").asText())) continue;
            String text = section.path("plainText").asText("").trim();
            if (!text.isEmpty()) sb.append(text).append("\n\n");
        }
        String result = sb.toString().trim();
        return result.isEmpty() ? null : result;
    }

    /** publicationDateUtc / dateOfInitialPublicationUtc are ISO-8601 without a zone offset (UTC implied);
     * falls back to the raw string if it doesn't parse. */
    private String formatPostedAt(String rawDate) {
        if (rawDate == null || rawDate.isBlank()) return null;
        try {
            String normalized = rawDate.length() > 19 ? rawDate.substring(0, 19) : rawDate;
            return LocalDateTime.parse(normalized)
                    .format(DateTimeFormatter.ofPattern("dd.MM.yyyy"));
        } catch (Exception e) {
            return rawDate;
        }
    }

    private static String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s;
    }
}

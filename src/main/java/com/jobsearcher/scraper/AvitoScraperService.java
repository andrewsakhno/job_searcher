package com.jobsearcher.scraper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;
import org.jsoup.select.Elements;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Scraper for https://career.avito.com — a single-company, boardless career site with no
 * public listing/search API. Vacancies are enumerated from the site's public sitemap index
 * (sitemap.xml -> per-category sub-sitemaps -> vacancy-detail locs), and each vacancy page
 * carries a schema.org {@code JobPosting} JSON-LD block that supplies title/description/location,
 * so every vacancy needs its own detail-page fetch (bounded-concurrency, see {@link #DETAIL_WORKERS}).
 *
 * Config entry (application.yml):
 *   scrapers.avito.enabled: true
 */
@Service
public class AvitoScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(AvitoScraperService.class);

    private static final String SITEMAP_INDEX_URL = "https://career.avito.com/sitemap.xml";
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final int TIMEOUT_MS = 30_000;
    private static final int DETAIL_WORKERS = 5;

    /** Captures the numeric vacancy id from a /vacancies/<category>/<id> detail URL. Both the
     * category segment and a trailing numeric id are required, so category/landing pages
     * (no trailing id) are not mistaken for vacancies. */
    private static final Pattern VACANCY_ID_PATTERN = Pattern.compile("/vacancies/[^/]+/(\\d+)");

    /** Avito's ld+json addressLocality reports the HQ city (Moscow) even for remote roles; the
     * authoritative display city is the page <title>'s "в городе <city>" suffix (site's own
     * Russian-language markup, so the literal is unavoidable). */
    private static final Pattern TITLE_CITY_PATTERN = Pattern.compile("в городе\\s+(.+?)\\s*$");

    private final JobSearcherProperties properties;
    private final ObjectMapper objectMapper;

    public AvitoScraperService(JobSearcherProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    public String getName() {
        return "Avito";
    }

    @Override
    public boolean isRefreshAvailable() {
        return true;
    }

    @Override
    public boolean supportsUrl(String url) {
        return url != null && url.contains("career.avito.com");
    }

    @Override
    public Optional<JobPosting> fetchSingleJob(String jobId, String url) {
        return Optional.ofNullable(fetchDetail(url));
    }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getAvito();
        if (!config.isEnabled()) return List.of();

        List<String> detailUrls = collectVacancyUrls();
        if (detailUrls.isEmpty()) {
            log.warn("Avito: no vacancy URLs found in sitemap");
            return List.of();
        }

        List<JobPosting> jobs = fetchDetailsConcurrently(detailUrls);
        log.info("Avito: {} jobs (from {} sitemap URLs)", jobs.size(), detailUrls.size());
        return jobs;
    }

    // ── sitemap crawl ───────────────────────────────────────────────────────

    /**
     * Fetches the sitemap index and every sub-sitemap, keeping vacancy-detail locs deduplicated
     * by their numeric vacancy id (the same vacancy can appear under several category paths).
     * A failed sub-sitemap is skipped rather than aborting the whole crawl.
     */
    private List<String> collectVacancyUrls() {
        Document index;
        try {
            index = fetchXml(SITEMAP_INDEX_URL);
        } catch (Exception e) {
            log.error("Avito: sitemap index fetch failed: {}", e.getMessage());
            return List.of();
        }

        List<String> urls = new ArrayList<>();
        Set<String> seenIds = new LinkedHashSet<>();
        Elements sitemapLocs = index.select("sitemap > loc");
        for (Element loc : sitemapLocs) {
            String sitemapUrl = loc.text().trim();
            if (sitemapUrl.isEmpty()) continue;

            Document sub;
            try {
                sub = fetchXml(sitemapUrl);
            } catch (Exception e) {
                log.debug("Avito: sub-sitemap fetch failed [{}]: {}", sitemapUrl, e.getMessage());
                continue;
            }

            for (Element urlLoc : sub.select("url > loc")) {
                String vacancyUrl = urlLoc.text().trim();
                String id = extractVacancyId(vacancyUrl);
                if (id == null || !seenIds.add(id)) continue;
                urls.add(vacancyUrl);
            }
        }
        return urls;
    }

    private Document fetchXml(String url) throws Exception {
        return Jsoup.connect(url)
                .userAgent(USER_AGENT)
                .parser(Parser.xmlParser())
                .timeout(TIMEOUT_MS)
                .get();
    }

    // ── detail fetch ────────────────────────────────────────────────────────

    private List<JobPosting> fetchDetailsConcurrently(List<String> urls) {
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(DETAIL_WORKERS, urls.size()));
        try {
            List<Future<JobPosting>> futures = new ArrayList<>();
            for (String url : urls) {
                Callable<JobPosting> task = () -> fetchDetail(url);
                futures.add(pool.submit(task));
            }
            List<JobPosting> jobs = new ArrayList<>();
            for (Future<JobPosting> future : futures) {
                try {
                    JobPosting job = future.get();
                    if (job != null) jobs.add(job);
                } catch (Exception e) {
                    log.debug("Avito: detail fetch failed: {}", e.getMessage());
                }
            }
            return jobs;
        } finally {
            pool.shutdown();
        }
    }

    /** Fetches one vacancy page and maps its JobPosting JSON-LD to a {@link JobPosting}, or
     * {@code null} when the URL has no parseable id, the fetch fails, or the page carries no
     * JobPosting — so the caller skips just that vacancy. */
    private JobPosting fetchDetail(String url) {
        String id = extractVacancyId(url);
        if (id == null) return null;

        Document doc;
        try {
            doc = Jsoup.connect(url).userAgent(USER_AGENT).timeout(TIMEOUT_MS).get();
        } catch (Exception e) {
            log.debug("Avito: detail page fetch failed [{}]: {}", url, e.getMessage());
            return null;
        }

        JsonNode posting = findJobPostingLd(doc);
        if (posting == null) {
            log.debug("Avito: no JobPosting JSON-LD on [{}]", url);
            return null;
        }

        String title = posting.path("title").asText("").trim();
        if (title.isEmpty()) {
            log.debug("Avito: skipping {} — empty title", id);
            return null;
        }

        String location = firstNonEmpty(
                titleCity(doc),
                posting.path("jobLocation").path("address").path("addressLocality").asText("").trim());
        List<String> locations = isRemote(location) || isRemote(title)
                ? List.of("Remote")
                : LocationParser.parse(location);

        String description = org.jsoup.nodes.Entities.unescape(posting.path("description").asText(""));

        JobPosting job = new JobPosting();
        job.setJobId("avito-" + id);
        job.setTitle(title);
        job.setCompany("Avito");
        job.setLocations(locations);
        job.setUrl(url);
        job.setSource("Avito");
        job.setDescription(description.isBlank() ? null : description);
        job.setPostedAtLabel(formatPostedAt(posting.path("datePosted").asText(null)));
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }

    /** Finds the {@code JobPosting} object among the page's (possibly several/array-wrapped) JSON-LD script tags. */
    private JsonNode findJobPostingLd(Document doc) {
        for (Element script : doc.select("script[type=application/ld+json]")) {
            try {
                JsonNode root = objectMapper.readTree(script.data());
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

    private String titleCity(Document doc) {
        Element titleEl = doc.selectFirst("title");
        if (titleEl == null) return "";
        Matcher m = TITLE_CITY_PATTERN.matcher(titleEl.text());
        return m.find() ? m.group(1).trim() : "";
    }

    /** Matches the Russian stem "удал" (as in "Удалённая работа") — Avito's ld+json omits
     * jobLocationType, so the title's remote-work label is the only structured signal available. */
    private boolean isRemote(String text) {
        return text != null && text.toLowerCase().contains("удал");
    }

    private String extractVacancyId(String url) {
        if (url == null) return null;
        Matcher m = VACANCY_ID_PATTERN.matcher(url);
        return m.find() ? m.group(1) : null;
    }

    private static String firstNonEmpty(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) return v;
        }
        return "";
    }

    /** datePosted is RFC3339 with a +03:00 offset; falls back to the raw string if it doesn't parse. */
    private String formatPostedAt(String datePosted) {
        if (datePosted == null || datePosted.isBlank()) return null;
        try {
            return OffsetDateTime.parse(datePosted).format(DateTimeFormatter.ofPattern("dd.MM.yyyy"));
        } catch (Exception e) {
            return datePosted;
        }
    }
}

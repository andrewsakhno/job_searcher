package com.jobsearcher.scraper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.StreamSupport;

/**
 * Scraper for https://it.pracuj.pl — Grupa Pracuj's IT-only subdomain of Poland's largest job
 * board. Like {@link TheProtocolItScraperService} (same corporate family), every server-rendered
 * page embeds its React Query cache in a {@code <script id="__NEXT_DATA__">} JSON blob, so no
 * HTML-scraping heuristics are needed for the data itself — but unlike theprotocol.it, plain
 * Jsoup/curl requests pass here with no Cloudflare challenge (confirmed live), so this scraper
 * needs none of TheProtocolIt's Playwright/cookie machinery.
 *
 * <p>Listing pages ({@code /praca?pn=N}, 50 offer-groups/page, react-query key {@code
 * ["jobOffers", ...]}, {@code state.data.groupedOffers}) already carry title/company/short
 * teaser description/salary/technologies, so {@link #fetchJobs()} paginates that endpoint. A
 * "group" is one job ad; it can list more than one {@code offers[]} entry when the same ad is
 * published for several locations, each with its own {@code partitionId}/detail URL — this
 * scraper files one {@link JobPosting} per such offer (not per group) since each has a distinct
 * URL and is the atomic unit {@code JobPostingRepository#findPrimaryId}'s URL-based duplicate
 * detection operates on. The full description (responsibilities/requirements/benefits) only
 * lives on the detail page (react-query key {@code ["jobOffer", ...]}), fetched lazily via
 * {@link #fetchSingleJob}.
 *
 * Config entry (application.yml):
 *   scrapers.pracuj.enabled: true
 *   scrapers.pracuj.urls:
 *     - "https://it.pracuj.pl/praca"
 */
@Service
public class PracujScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(PracujScraperService.class);

    private static final String DEFAULT_LISTING_URL = "https://it.pracuj.pl/praca";
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final int TIMEOUT_MS = 30_000;
    private static final int RESULTS_PER_PAGE = 50;
    private static final int MAX_PAGES = 200;
    private static final String JOB_ID_PREFIX = "pracuj-";

    private final JobSearcherProperties properties;
    private final ObjectMapper objectMapper;

    public PracujScraperService(JobSearcherProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    public String getName() {
        return "Pracuj.pl";
    }

    @Override
    public boolean isRefreshAvailable() {
        return true;
    }

    @Override
    public boolean supportsUrl(String url) {
        return url != null && url.contains("pracuj.pl") && url.contains(",oferta,");
    }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getPracuj();
        if (!config.isEnabled()) return List.of();

        List<String> baseUrls = config.getUrls().isEmpty()
                ? List.of(DEFAULT_LISTING_URL)
                : config.getUrls();

        List<JobPosting> all = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        for (String baseUrl : baseUrls) {
            for (JobPosting job : fetchAllPages(baseUrl)) {
                if (seenIds.add(job.getJobId())) all.add(job);
            }
        }
        log.info("Pracuj.pl: {} jobs total", all.size());
        return all;
    }

    @Override
    public Optional<JobPosting> fetchSingleJob(String jobId, String url) {
        try {
            Document doc = Jsoup.connect(url)
                    .userAgent(USER_AGENT)
                    .header("Accept-Language", "pl-PL,pl;q=0.9")
                    .timeout(TIMEOUT_MS)
                    .get();

            JsonNode data = findQueryData(readNextData(doc), "jobOffer");
            if (data == null) {
                log.warn("Pracuj.pl: fetchSingleJob {} — no offer data on {}", jobId, url);
                return Optional.empty();
            }

            JsonNode attributes = data.path("attributes");
            String title = attributes.path("jobTitle").asText("").trim();
            if (title.isEmpty()) {
                log.warn("Pracuj.pl: fetchSingleJob {} — empty title", jobId);
                return Optional.empty();
            }

            JobPosting job = new JobPosting();
            job.setJobId(jobId);
            job.setTitle(title);
            job.setCompany(blankToNull(attributes.path("displayEmployerName").asText("")));
            job.setLocations(parseWorkplaces(attributes.path("workplaces")));
            job.setUrl(url);
            job.setSource(getName());
            job.setSalary(extractDetailSalary(attributes.path("employment").path("typesOfContracts")));
            job.setSkills(extractDetailSkills(data.path("textSections")));
            job.setDescription(buildDetailDescription(data.path("textSections")));
            job.setPostedAtLabel(formatPostedAt(
                    data.path("publicationDetails").path("dateOfInitialPublicationUtc").asText(null)));
            return Optional.of(job);
        } catch (Exception e) {
            log.warn("Pracuj.pl: fetchSingleJob {} — fetch failed: {}", jobId, e.getMessage());
            return Optional.empty();
        }
    }

    // ── listing pages ───────────────────────────────────────────────────────

    private List<JobPosting> fetchAllPages(String baseUrl) {
        List<JobPosting> all = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        int pageCount = 1;

        for (int page = 1; page <= Math.min(pageCount, MAX_PAGES); page++) {
            String url = baseUrl.contains("?") ? baseUrl + "&pn=" + page : baseUrl + "?pn=" + page;
            JsonNode data = fetchOffersData(url, page);
            if (data == null) break;

            if (page == 1) {
                int totalGroups = data.path("groupedOffersTotalCount").asInt(0);
                pageCount = Math.max(1, (int) Math.ceil(totalGroups / (double) RESULTS_PER_PAGE));
            }

            JsonNode groups = data.path("groupedOffers");
            if (!groups.isArray() || groups.isEmpty()) break;

            boolean anyNew = false;
            for (JsonNode group : groups) {
                for (JobPosting job : parseGroup(group)) {
                    if (seenIds.add(job.getJobId())) {
                        all.add(job);
                        anyNew = true;
                    }
                }
            }
            if (!anyNew) break;
        }
        return all;
    }

    private JsonNode fetchOffersData(String url, int pageNum) {
        try {
            Document doc = Jsoup.connect(url)
                    .userAgent(USER_AGENT)
                    .header("Accept-Language", "pl-PL,pl;q=0.9")
                    .timeout(TIMEOUT_MS)
                    .get();
            JsonNode data = findQueryData(readNextData(doc), "jobOffers");
            if (data == null) log.debug("Pracuj.pl: page {} — no jobOffers query data", pageNum);
            return data;
        } catch (Exception e) {
            log.warn("Pracuj.pl: page {} fetch failed: {}", pageNum, e.getMessage());
            return null;
        }
    }

    private List<JobPosting> parseGroup(JsonNode group) {
        String title = group.path("jobTitle").asText("").trim();
        JsonNode offers = group.path("offers");
        if (title.isEmpty() || !offers.isArray()) return List.of();

        String company = blankToNull(group.path("companyName").asText(""));
        String skills = extractListingSkills(group.path("technologies"));
        String salary = blankToNull(group.path("salaryDisplayText").asText(""));
        String description = blankToNull(group.path("jobDescription").asText(""));
        String postedAtLabel = formatPostedAt(group.path("lastPublicated").asText(null));

        List<JobPosting> result = new ArrayList<>();
        for (JsonNode offer : offers) {
            String partitionId = offer.path("partitionId").asText("");
            String url = offer.path("offerAbsoluteUri").asText("");
            if (partitionId.isEmpty() || url.isEmpty()) continue;

            JobPosting job = new JobPosting();
            job.setJobId(JOB_ID_PREFIX + partitionId);
            job.setTitle(title);
            job.setCompany(company);
            job.setLocations(LocationParser.parse(offer.path("displayWorkplace").asText("")));
            job.setUrl(url);
            job.setSource(getName());
            job.setSalary(salary);
            job.setSkills(skills);
            job.setDescription(description);
            job.setPostedAtLabel(postedAtLabel);
            job.setDiscoveredAt(LocalDateTime.now());
            job.setNotified(false);
            result.add(job);
        }
        return result;
    }

    // ── shared react-query / HTTP plumbing ──────────────────────────────────

    private JsonNode readNextData(Document doc) throws Exception {
        Element script = doc.getElementById("__NEXT_DATA__");
        if (script == null) throw new IllegalStateException("no __NEXT_DATA__ script tag found");
        return objectMapper.readTree(script.data());
    }

    /** Finds the {@code state.data} of the react-query cache entry whose {@code queryKey[0]} matches. */
    private JsonNode findQueryData(JsonNode nextData, String queryKeyName) {
        JsonNode queries = nextData.path("props").path("pageProps").path("dehydratedState").path("queries");
        if (!queries.isArray()) return null;
        for (JsonNode query : queries) {
            JsonNode key = query.path("queryKey");
            if (key.isArray() && !key.isEmpty() && queryKeyName.equals(key.get(0).asText())) {
                JsonNode data = query.path("state").path("data");
                return data.isMissingNode() || data.isNull() ? null : data;
            }
        }
        return null;
    }

    // ── field-parsing helpers ───────────────────────────────────────────────

    private List<String> parseWorkplaces(JsonNode workplaces) {
        List<String> result = new ArrayList<>();
        if (workplaces.isArray()) {
            for (JsonNode wp : workplaces) {
                String addr = wp.path("displayAddress").asText("").trim();
                if (!addr.isEmpty()) result.add(addr);
            }
        }
        return result;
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

    /** Detail page carries no separate technologies array — expected/optional skills live as {@code technologies-*} text sections instead. */
    private String extractDetailSkills(JsonNode textSections) {
        if (!textSections.isArray()) return null;
        List<String> names = new ArrayList<>();
        for (JsonNode section : textSections) {
            String type = section.path("sectionType").asText("");
            if (!type.equals("technologies-expected") && !type.equals("technologies-optional")) continue;
            for (JsonNode el : section.path("textElements")) {
                String name = el.asText("").trim();
                if (!name.isEmpty()) names.add(name);
            }
        }
        return names.isEmpty() ? null : String.join(",", names);
    }

    private String extractDetailSalary(JsonNode typesOfContracts) {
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

            String currency = salary.path("currency").path("symbol").asText("").trim();
            String unit = salary.path("timeUnit").path("shortForm").path("name").asText("").trim();
            String kind = contract.path("pracujPlName").asText("").trim();

            StringBuilder sb = new StringBuilder(range);
            if (!currency.isEmpty()) sb.append(' ').append(currency);
            if (!unit.isEmpty()) sb.append('/').append(unit);
            if (!kind.isEmpty()) sb.append(" (").append(kind).append(')');
            parts.add(sb.toString());
        }
        return parts.isEmpty() ? null : String.join(" | ", parts);
    }

    /** Skips {@code technologies-*} sections — already captured via {@link #extractDetailSkills}. */
    private String buildDetailDescription(JsonNode textSections) {
        if (!textSections.isArray()) return null;
        StringBuilder sb = new StringBuilder();
        for (JsonNode section : textSections) {
            if (section.path("sectionType").asText("").startsWith("technologies-")) continue;
            String text = section.path("plainText").asText("").trim();
            if (!text.isEmpty()) sb.append(text).append("\n\n");
        }
        String result = sb.toString().trim();
        return result.isEmpty() ? null : result;
    }

    /** lastPublicated / dateOfInitialPublicationUtc are ISO-8601 with fractional seconds + "Z" (UTC);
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

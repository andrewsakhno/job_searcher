package com.jobsearcher.scraper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final JobSearcherProperties properties;

    public BulldogJobScraperService(JobSearcherProperties properties) {
        this.properties = properties;
    }

    @Override
    public String getName() { return "BulldogJob"; }

    @Override
    public boolean isRefreshAvailable() { return true; }

    @Override
    public Optional<JobPosting> fetchSingleJob(String jobId, String url) {
        try {
            Document doc = Jsoup.connect(url)
                    .userAgent(USER_AGENT)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "pl-PL,pl;q=0.9,en-US;q=0.8,en;q=0.7")
                    .header("Referer", BASE_URL + "/")
                    .timeout(TIMEOUT_MS)
                    .get();

            // Primary path: Next.js __NEXT_DATA__ contains the full structured offer object
            Element nextDataEl = doc.getElementById("__NEXT_DATA__");
            if (nextDataEl != null) {
                String rawJson = nextDataEl.data();
                log.debug("BulldogJob: fetchSingleJob {} — __NEXT_DATA__ raw ({} chars):\n{}",
                          jobId, rawJson.length(), rawJson);
                try {
                    JsonNode root = MAPPER.readTree(rawJson);
                    JsonNode pageProps = root.path("props").path("pageProps");
                    log.debug("BulldogJob: fetchSingleJob {} — pageProps keys: {}", jobId, jsonKeys(pageProps));
                    for (String offerKey : new String[]{"offer", "job", "posting", "vacancy", "data"}) {
                        JsonNode offerNode = pageProps.path(offerKey);
                        if (!offerNode.isObject()) continue;
                        log.debug("BulldogJob: fetchSingleJob {} — found '{}', keys: {}",
                                  jobId, offerKey, jsonKeys(offerNode));
                        // Try direct (e.g. pageProps.offer = {title, ...})
                        Optional<JobPosting> result = parseOfferJson(offerNode, jobId, url);
                        if (result.isPresent()) return result;
                        // Try one level deeper (e.g. pageProps.data = {job: {title, ...}})
                        for (JsonNode child : offerNode) {
                            if (child.isObject()) {
                                result = parseOfferJson(child, jobId, url);
                                if (result.isPresent()) return result;
                            }
                        }
                    }
                    log.warn("BulldogJob: fetchSingleJob {} — __NEXT_DATA__ present but no offer key found; " +
                             "pageProps keys: {}", jobId, jsonKeys(pageProps));
                } catch (Exception e) {
                    log.warn("BulldogJob: fetchSingleJob {} — __NEXT_DATA__ parse error: {}", jobId, e.getMessage());
                }
            } else {
                log.debug("BulldogJob: fetchSingleJob {} — no __NEXT_DATA__ script tag; page body (first 3000):\n{}",
                          jobId, doc.body() != null ? doc.body().html().substring(0, Math.min(doc.body().html().length(), 3000)) : "(no body)");
            }

            // HTML fallback: Tailwind label-value sections
            Element h1 = doc.selectFirst("h1");
            String title = h1 != null ? h1.text().trim() : null;
            if (title == null || title.isEmpty()) {
                log.warn("BulldogJob: fetchSingleJob {} — no h1 and no __NEXT_DATA__ offer (CSR page?)", jobId);
                return Optional.empty();
            }

            Element logoImg = doc.selectFirst("img[class*=logo][alt]");
            if (logoImg == null) logoImg = doc.selectFirst("img[alt]");
            String company = logoImg != null ? logoImg.attr("alt").trim() : null;
            if (company != null && company.isEmpty()) company = null;

            String locationText = extractLabeledText(doc, "Location");
            if (locationText == null) locationText = extractLabeledText(doc, "Lokalizacja");
            List<String> locations = locationText != null ? LocationParser.parse(locationText) : List.of();

            Elements grayLabels = doc.select("[class*=text-gray-400]");
            log.debug("BulldogJob: fetchSingleJob {} — HTML fallback: {} text-gray-400 elements found", jobId, grayLabels.size());
            grayLabels.forEach(el ->
                    log.debug("BulldogJob: fetchSingleJob {} — label <{}>: '{}'", jobId, el.tagName(), el.text()));

            List<String> skillList = new ArrayList<>();
            for (String label : List.of("Technologies", "Skills", "Requirements",
                                        "Technologie", "Wymagania", "Wymagania techniczne", "Umiejętności")) {
                skillList.addAll(extractLabeledItems(doc, label));
            }
            skillList = skillList.stream().distinct().collect(Collectors.toList());

            if (locations.isEmpty() && skillList.isEmpty()) {
                log.warn("BulldogJob: fetchSingleJob {} — HTML fallback: no location/skills found", jobId);
            }

            String salary = null;
            for (Element el : doc.getAllElements()) {
                String text = el.ownText().trim();
                if (text.contains("PLN") && text.matches(".*\\d.*")) { salary = text; break; }
            }

            JobPosting job = new JobPosting();
            job.setJobId(jobId);
            job.setTitle(title);
            job.setCompany(company);
            job.setUrl(url);
            job.setSource("BulldogJob");
            job.setSalary(salary);
            job.setLocations(locations);
            if (!skillList.isEmpty()) job.setSkills(String.join(", ", skillList));
            return Optional.of(job);

        } catch (HttpStatusException e) {
            log.warn("BulldogJob: fetchSingleJob {} — HTTP {}: {}", jobId, e.getStatusCode(), url);
            return Optional.empty();
        } catch (IOException e) {
            log.warn("BulldogJob: fetchSingleJob {} — fetch failed: {}", jobId, e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * Builds a JobPosting from a JSON offer node extracted from {@code __NEXT_DATA__}.
     * Tries common field-name conventions used by job boards (offer, company, locations, technologies, etc.).
     * Returns empty if no title can be found in the node.
     */
    private Optional<JobPosting> parseOfferJson(JsonNode offer, String jobId, String url) {
        // BulldogJob uses "position" as the title field; generic fallback to "title"/"name"
        String title = jsonText(offer, "position", "title", "name");
        if (title == null || title.isEmpty()) return Optional.empty();

        // Company: offer.company.name
        String company = null;
        JsonNode companyNode = offer.path("company");
        if (companyNode.isObject()) company = jsonText(companyNode, "name", "companyName", "title");
        if (company == null) company = jsonText(offer, "companyName", "employer");

        // Locations: BulldogJob — offer.locations[].location.cityPl
        List<String> locations = new ArrayList<>();
        JsonNode locArr = offer.path("locations");
        if (locArr.isArray()) {
            for (JsonNode l : locArr) {
                String t = null;
                if (l.isTextual()) {
                    t = l.asText();
                } else {
                    // Direct city field (generic)
                    t = jsonText(l, "city", "name", "place", "label");
                    // BulldogJob: {address, location: {cityPl, cityEn}}
                    if (t == null) {
                        JsonNode nested = l.path("location");
                        if (nested.isObject()) t = jsonText(nested, "cityPl", "cityEn", "city", "name");
                    }
                }
                if (t != null && !t.isEmpty()) locations.addAll(LocationParser.parse(t));
            }
        } else {
            String locText = jsonText(offer, "location", "city", "place", "workPlace", "workLocation");
            if (locText != null) locations = LocationParser.parse(locText);
        }

        // Skills: BulldogJob uses "technologyTags" (string array); fallback to other conventions
        List<String> skills = new ArrayList<>();
        for (String key : new String[]{"technologyTags", "technologies", "skills", "requiredSkills", "techStack", "tags"}) {
            JsonNode arr = offer.path(key);
            if (arr.isArray()) {
                for (JsonNode s : arr) {
                    String t = s.isTextual() ? s.asText() : jsonText(s, "name", "value", "label", "slug");
                    if (t != null && !t.isEmpty()) skills.add(t);
                }
            }
        }
        // BulldogJob: "roles" as job-category fallback when no tech tags (e.g. analyst, qa roles)
        if (skills.isEmpty()) {
            JsonNode roles = offer.path("roles");
            if (roles.isArray()) {
                for (JsonNode r : roles) {
                    if (r.isTextual() && !r.asText().isEmpty()) skills.add(r.asText());
                }
            }
        }

        // Salary: BulldogJob uses employmentSalary / b2bSalary / otherSalary objects
        String salary = parseBulldogSalary(offer);

        // Description: BulldogJob — offer.details (responsibilities, HTML) + offer.requirements (HTML)
        String description = buildDescription(offer);

        log.debug("BulldogJob: fetchSingleJob {} — __NEXT_DATA__: title={}, company={}, locations={}, skills={}",
                  jobId, title, company, locations, skills);

        List<String> dedupedSkills = skills.stream().distinct().collect(Collectors.toList());
        JobPosting job = new JobPosting();
        job.setJobId(jobId);
        job.setTitle(title);
        job.setCompany(company);
        job.setUrl(url);
        job.setSource("BulldogJob");
        job.setSalary(salary);
        job.setLocations(locations);
        if (!dedupedSkills.isEmpty()) job.setSkills(String.join(", ", dedupedSkills));
        job.setDescription(description);
        return Optional.of(job);
    }

    /**
     * Builds the vacancy description from BulldogJob's {@code details} (responsibilities) and
     * {@code requirements} fields — both raw HTML strings, kept as-is like NoFluffJobsScraperService
     * does, since the description is only ever consumed by CvMatchService's Gemini prompt, not rendered in the UI.
     */
    private String buildDescription(JsonNode offer) {
        StringBuilder sb = new StringBuilder();
        String details = jsonText(offer, "details");
        if (details != null) sb.append(details);

        String requirements = jsonText(offer, "requirements");
        if (requirements != null) {
            if (sb.length() > 0) sb.append("\n\n");
            sb.append("<p><strong>Requirements</strong></p>").append(requirements);
        }

        return sb.length() > 0 ? sb.toString() : null;
    }

    /**
     * Parses BulldogJob salary from employmentSalary / b2bSalary / otherSalary.
     * Each node is either null or {from, to, currency} with numeric/string values.
     */
    private String parseBulldogSalary(JsonNode offer) {
        for (String key : new String[]{"employmentSalary", "b2bSalary", "otherSalary", "salary"}) {
            JsonNode sal = offer.path(key);
            if (sal.isNull() || sal.isMissingNode()) continue;
            if (sal.isTextual()) return sal.asText().trim();
            if (sal.isObject()) {
                String from     = sal.path("from").isNull() ? null : sal.path("from").asText();
                String to       = sal.path("to").isNull()   ? null : sal.path("to").asText();
                String currency = jsonText(sal, "currency", "type");
                if (from != null || to != null) {
                    String label = key.equals("b2bSalary") ? " (b2b)" : key.equals("employmentSalary") ? " (uop)" : "";
                    return (from != null ? from : "") + (to != null ? "–" + to : "") +
                           " " + (currency != null ? currency : "PLN") + label;
                }
            }
        }
        return null;
    }

    /** Returns the text value of the first matching non-empty key in a JsonNode. */
    private String jsonText(JsonNode node, String... keys) {
        for (String key : keys) {
            JsonNode n = node.path(key);
            if (n.isTextual()) {
                String val = n.asText().trim();
                if (!val.isEmpty()) return val;
            }
        }
        return null;
    }

    private List<String> jsonKeys(JsonNode node) {
        List<String> keys = new ArrayList<>();
        node.fieldNames().forEachRemaining(keys::add);
        return keys;
    }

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

    /**
     * Finds a labeled section whose label <p> (class containing "text-gray-400") matches
     * {@code labelName} (case-insensitive) and returns the concatenated text of the sibling
     * value <div>, or null if not found.
     *
     * Structure expected:
     *   <div>
     *     <p class="text-gray-400 ...">LabelName</p>
     *     <div><p ...>value</p></div>
     *   </div>
     */
    private String extractLabeledText(Document doc, String labelName) {
        for (Element labelEl : doc.select("p[class*=text-gray-400]")) {
            if (labelEl.text().trim().equalsIgnoreCase(labelName)) {
                Element valueDiv = siblingDiv(labelEl);
                if (valueDiv != null) {
                    String text = valueDiv.text().trim();
                    if (!text.isEmpty()) return text;
                }
            }
        }
        return null;
    }

    /**
     * Like {@link #extractLabeledText} but returns one entry per direct child of the value div
     * (useful when a section contains multiple skill/technology items as separate child elements).
     * Falls back to a single-item list of the whole div text when no children have text.
     */
    private List<String> extractLabeledItems(Document doc, String labelName) {
        for (Element labelEl : doc.select("p[class*=text-gray-400]")) {
            if (labelEl.text().trim().equalsIgnoreCase(labelName)) {
                Element valueDiv = siblingDiv(labelEl);
                if (valueDiv != null) {
                    List<String> items = valueDiv.children().stream()
                            .map(el -> el.text().trim())
                            .filter(t -> !t.isEmpty())
                            .collect(Collectors.toList());
                    if (!items.isEmpty()) return items;
                    String text = valueDiv.text().trim();
                    if (!text.isEmpty()) return List.of(text);
                }
            }
        }
        return List.of();
    }

    /** Returns the first sibling &lt;div&gt; of {@code el} within the same parent. */
    private Element siblingDiv(Element el) {
        Element parent = el.parent();
        if (parent == null) return null;
        for (Element child : parent.children()) {
            if (child != el && child.tagName().equals("div")) return child;
        }
        return null;
    }
}

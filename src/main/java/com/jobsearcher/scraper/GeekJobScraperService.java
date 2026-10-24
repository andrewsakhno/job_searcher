package com.jobsearcher.scraper;

import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JobType;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Scraper for geekjob.ru — IT &amp; digital board, server-rendered list of 20 cards per page
 * ({@code /vacancies}, {@code /vacancies/2}, …), newest first. The site has no server-side keyword
 * filter (the {@code qs} param is applied client-side), so marketing/design postings are dropped
 * here via {@link TechRelevance} on the title. Dates are Russian "20 октября" labels.
 */
@Service
public class GeekJobScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(GeekJobScraperService.class);
    private static final String BASE_URL = "https://geekjob.ru";
    private static final String DEFAULT_URL = BASE_URL + "/vacancies";
    private static final String JOB_PATH = "/vacancy/";
    private static final int MAX_PAGES = 15;
    private static final String REMOTE = "Remote";

    private final JobSearcherProperties properties;
    private final ScraperHttpClient http;

    public GeekJobScraperService(JobSearcherProperties properties, ScraperHttpClient http) {
        this.properties = properties;
        this.http = http;
    }

    @Override
    public String getName() { return "GeekJob"; }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getGeekjob();
        if (!config.isEnabled()) return List.of();

        List<String> urls = config.getUrls().isEmpty() ? List.of(DEFAULT_URL) : config.getUrls();
        LocalDate today = LocalDate.now();
        LocalDate cutoff = config.getMaxAgeDays() > 0 ? today.minusDays(config.getMaxAgeDays()) : null;
        List<JobPosting> result = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();

        for (String url : urls) {
            int parsed = 0;
            for (int page = 1; page <= MAX_PAGES; page++) {
                String html = http.getHtml(getName(), page == 1 ? url : url.replaceAll("/$", "") + "/" + page);
                if (html == null) break;

                Document doc = Jsoup.parse(html, BASE_URL);
                List<Element> cards = doc.select("#serplist > li.collection-item");
                if (cards.isEmpty()) break;

                int fresh = 0;
                for (Element card : cards) {
                    Element dateEl = card.selectFirst("time");
                    String dateLabel = dateEl != null ? dateEl.text().trim() : null;
                    Optional<LocalDate> posted = PostedDateLabelParser.parse(dateLabel, today);
                    if (PostedDateLabelParser.isOlderThan(posted, cutoff)) continue;
                    fresh++;

                    JobPosting job = parseCard(card, dateLabel);
                    if (job != null && seenIds.add(job.getJobId())) {
                        result.add(job);
                        parsed++;
                    }
                }
                if (fresh == 0) break;
            }
            log.info("GeekJob: [{}] → {} jobs", url, parsed);
        }

        log.info("GeekJob: total {} jobs across {} URLs", result.size(), urls.size());
        return result;
    }

    private JobPosting parseCard(Element card, String dateLabel) {
        Element titleEl = card.selectFirst("a.title[href^=" + JOB_PATH + "]");
        if (titleEl == null) return null;
        String title = titleEl.text().trim();
        String id = titleEl.attr("href").substring(JOB_PATH.length()).replaceAll("/$", "");
        if (title.isBlank() || id.isBlank() || !TechRelevance.matches(title)) return null;

        Element companyEl = card.selectFirst("p.company-name a");
        Element salaryEl = card.selectFirst("span.salary");
        // First .info block holds "City, Country<br><span class=salary>…</span>" inside one link.
        Element infoLink = card.selectFirst("div.info a");
        String location = infoLink != null ? infoLink.ownText().trim() : "";

        List<String> locations = new ArrayList<>();
        if (card.selectFirst("span.remote-label") != null) locations.add(REMOTE);
        if (!location.isBlank()) locations.add(location);

        String salary = salaryEl != null ? salaryEl.text().trim() : "";

        JobPosting job = new JobPosting();
        job.setJobId("geekjob-" + id);
        job.setTitle(title);
        job.setCompany(companyEl != null && !companyEl.text().isBlank() ? companyEl.text().trim() : null);
        job.setLocations(locations);
        job.setUrl(titleEl.absUrl("href"));
        job.setSource(getName());
        job.setSalary(salary.isBlank() ? null : salary);
        job.setPostedAtLabel(dateLabel);
        job.setJobType(JobType.VACANCY);
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }
}

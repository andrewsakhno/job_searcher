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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Scraper for remocate.app — remote &amp; relocation jobs (Next.js SSR). Category pages such as
 * {@code /job-categories/development?page=N} render 20 cards each, newest first (featured cards are
 * pinned on top, so paging stops only when a whole page is past {@code maxAgeDays}).
 * Each card carries "Remote"/"Relocation" plus a country chip.
 */
@Service
public class RemocateScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(RemocateScraperService.class);
    private static final String BASE_URL = "https://www.remocate.app";
    private static final String DEFAULT_URL = BASE_URL + "/job-categories/development";
    private static final String JOB_PATH = "/jobs/";
    private static final int MAX_PAGES = 15;

    private final JobSearcherProperties properties;
    private final ScraperHttpClient http;

    public RemocateScraperService(JobSearcherProperties properties, ScraperHttpClient http) {
        this.properties = properties;
        this.http = http;
    }

    @Override
    public String getName() { return "Remocate"; }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getRemocate();
        if (!config.isEnabled()) return List.of();

        List<String> urls = config.getUrls().isEmpty() ? List.of(DEFAULT_URL) : config.getUrls();
        LocalDate cutoff = config.getMaxAgeDays() > 0 ? LocalDate.now().minusDays(config.getMaxAgeDays()) : null;
        List<JobPosting> result = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();

        for (String url : urls) {
            int parsed = 0;
            for (int page = 1; page <= MAX_PAGES; page++) {
                String html = http.getHtml(getName(), url + (url.contains("?") ? "&" : "?") + "page=" + page);
                if (html == null) break;

                Document doc = Jsoup.parse(html, BASE_URL);
                List<Element> cards = doc.select("a[href^=" + JOB_PATH + "]:has(h2)");
                if (cards.isEmpty()) break;

                int fresh = 0;
                for (Element card : cards) {
                    Element timeEl = card.selectFirst("time[datetime]");
                    String publishedAt = timeEl != null ? timeEl.attr("datetime") : null;
                    Optional<LocalDate> posted = PostedDateLabelParser.parseIsoDate(publishedAt);
                    if (PostedDateLabelParser.isOlderThan(posted, cutoff)) continue;
                    fresh++;

                    JobPosting job = parseCard(card, publishedAt);
                    if (job != null && seenIds.add(job.getJobId())) {
                        result.add(job);
                        parsed++;
                    }
                }
                if (fresh == 0) break;
            }
            log.info("Remocate: [{}] → {} jobs", url, parsed);
        }

        log.info("Remocate: total {} jobs across {} URLs", result.size(), urls.size());
        return result;
    }

    private JobPosting parseCard(Element card, String publishedAt) {
        Element titleEl = card.selectFirst("h2");
        String slug = card.attr("href").substring(JOB_PATH.length()).replaceAll("/$", "");
        if (titleEl == null || titleEl.text().isBlank() || slug.isBlank()) return null;

        Element companyEl = titleEl.nextElementSibling();
        // Chips after the header row: work mode ("Remote"/"Relocation") and country; skip the "Featured" badge.
        Set<String> locations = new LinkedHashSet<>();
        Element header = titleEl.parent() != null ? titleEl.parent().parent() : null;
        Element chipRow = header != null ? header.nextElementSibling() : null;
        if (chipRow != null) {
            for (Element chip : chipRow.children()) {
                String text = chip.text().trim();
                if (!text.isBlank()) locations.add(text);
            }
        }

        JobPosting job = new JobPosting();
        job.setJobId("remocate-" + slug);
        job.setTitle(titleEl.text().trim());
        job.setCompany(companyEl != null && !companyEl.text().isBlank() ? companyEl.text().trim() : null);
        job.setLocations(new ArrayList<>(locations));
        job.setUrl(card.absUrl("href"));
        job.setSource(getName());
        job.setPostedAtLabel(publishedAt);
        job.setJobType(JobType.VACANCY);
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }
}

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

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Scraper for nodesk.co — static (Hugo) site; each category/tag page (e.g. /remote-jobs/engineering/)
 * server-renders its latest ~50 cards. No pagination (page/2 redirects back) and the RSS feeds are
 * capped at 10 items, so coverage is widened by configuring several category/tag pages instead.
 */
@Service
public class NoDeskScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(NoDeskScraperService.class);
    private static final String BASE_URL = "https://nodesk.co";
    private static final String JOB_PATH = "/remote-jobs/";
    private static final String COMPANY_PATH = "/remote-companies/";
    private static final String DEFAULT_URL = BASE_URL + JOB_PATH + "engineering/";
    private static final String REMOTE = "Remote";

    private final JobSearcherProperties properties;
    private final ScraperHttpClient http;

    public NoDeskScraperService(JobSearcherProperties properties, ScraperHttpClient http) {
        this.properties = properties;
        this.http = http;
    }

    @Override
    public String getName() { return "NoDesk"; }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getNodesk();
        if (!config.isEnabled()) return List.of();

        List<String> urls = config.getUrls().isEmpty() ? List.of(DEFAULT_URL) : config.getUrls();
        List<JobPosting> result = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();

        for (String url : urls) {
            String html = http.getHtml(getName(), url);
            if (html == null) continue;

            Document doc = Jsoup.parse(html, BASE_URL);
            int parsed = 0;
            // Job cards are the only <li> with a company link; this skips the category/tag nav lists.
            for (Element titleLink : doc.select("li:has(h3 a[href^=" + COMPANY_PATH + "]) h2 > a[href^=" + JOB_PATH + "]")) {
                JobPosting job = parseCard(titleLink);
                if (job != null && seenIds.add(job.getJobId())) {
                    result.add(job);
                    parsed++;
                }
            }
            log.info("NoDesk: [{}] → {} jobs", url, parsed);
        }

        log.info("NoDesk: total {} jobs across {} pages", result.size(), urls.size());
        return result;
    }

    private JobPosting parseCard(Element titleLink) {
        Element card = titleLink.closest("li");
        String slug = titleLink.attr("href").replace(JOB_PATH, "").replaceAll("/$", "");
        String title = titleLink.text().trim();
        if (card == null || slug.isBlank() || title.isBlank()) return null;

        Element companyEl = card.selectFirst("h3 a");
        Element regionEl = card.selectFirst("h5");
        String region = regionEl != null ? regionEl.text().trim() : "";
        List<String> locations = region.isBlank() ? List.of(REMOTE) : List.of(REMOTE, region);

        // Tag pills: links (e.g. "Python") and plain spans (e.g. "Remote Work").
        Set<String> tags = new LinkedHashSet<>();
        for (Element pill : card.select("ul.list li > a, ul.list li > span")) {
            String text = pill.text().trim();
            if (!text.isBlank()) tags.add(text);
        }

        Element timeEl = card.selectFirst("time[datetime]");

        JobPosting job = new JobPosting();
        job.setJobId("nodesk-" + slug);
        job.setTitle(title);
        job.setCompany(companyEl != null && !companyEl.text().isBlank() ? companyEl.text().trim() : null);
        job.setLocations(locations);
        job.setUrl(titleLink.absUrl("href"));
        job.setSource("NoDesk");
        job.setSkills(tags.isEmpty() ? null : String.join(",", tags));
        job.setPostedAtLabel(timeEl != null ? timeEl.attr("datetime") : null);
        job.setJobType(JobType.VACANCY);
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }
}

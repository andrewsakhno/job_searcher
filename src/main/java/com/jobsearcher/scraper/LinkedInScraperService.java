package com.jobsearcher.scraper;

import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.service.JobFilterService;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
public class LinkedInScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(LinkedInScraperService.class);
    // Modified pattern to match the text before "?" which represents the job ID in the provided format
    // e.g., https://pl.linkedin.com/jobs/view/java-developer-freelance-at-netguru-4399856815
    private static final Pattern JOB_ID_PATTERN = Pattern.compile("/jobs/view/([^/?]+)");

    private final JobFilterService filterService;
    private final JobSearcherProperties properties;

    public LinkedInScraperService(JobFilterService filterService, JobSearcherProperties properties) {
        this.filterService = filterService;
        this.properties = properties;
    }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getLinkedin();
        if (!config.isEnabled()) return List.of();

        List<String> filter = filterService.parse(properties.getSearch().getFilter());
        List<JobPosting> all = new ArrayList<>();
        for (String url : config.getUrls()) {
            all.addAll(scrapeUrl(url, filter));
        }
        return all;
    }

    private List<JobPosting> scrapeUrl(String searchUrl, List<String> filter) {
        try {
            Document doc = Jsoup.connect(searchUrl)
                    .userAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .timeout(30_000)
                    .get();

            Elements cards = doc.select("li");

            List<JobPosting> parsed = cards.stream()
                    .map(this::parseCard)
                    .filter(job -> job != null)
                    .collect(Collectors.toList());

            List<JobPosting> result = new ArrayList<>();
            for (JobPosting job : parsed) {
                String filterText = job.getTitle() + " " + job.getCompany() + " " + job.getLocation();
                if (!filterService.matches(filterText, filter)) continue;

                job.setDescription(fetchDescription(job.getUrl()));
                result.add(job);
            }

            log.info("LinkedIn [{}]: {} items, {} passed filter", searchUrl, cards.size(), result.size());
            return result;

        } catch (Exception e) {
            log.error("LinkedIn: failed to scrape [{}]: {}", searchUrl, e.getMessage());
            return List.of();
        }
    }

    private String fetchDescription(String jobUrl) {
        try {
            Thread.sleep(3000);

            Document doc = Jsoup.connect(jobUrl)
                    .userAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .timeout(30_000)
                    .get();

            Element descEl = doc.selectFirst("div.show-more-less-html__markup");
            if (descEl == null) descEl = doc.selectFirst("div.description__text");
            return descEl != null ? descEl.text() : "";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "";
        } catch (Exception e) {
            log.warn("LinkedIn: failed to fetch description for [{}]: {}", jobUrl, e.getMessage());
            return "";
        }
    }

    private JobPosting parseCard(Element li) {
        Element link = li.selectFirst("a.base-card__full-link");
        if (link == null) {
            link = li.selectFirst("a[href*='/jobs/view/']");
        }
        if (link == null || link.absUrl("href").isBlank()) return null;
        String jobId = extractJobId(link.absUrl("href"));
        if (jobId == null) return null;

        // Added null verifications
        Element titleEl = li.selectFirst("h3.base-search-card__title");
        if (titleEl == null || titleEl.text().trim().isBlank()) return null;
        Element companyEl = li.selectFirst("h4.base-search-card__subtitle");
        String company = companyEl != null ? companyEl.text().trim() : null;

        Element locationEl = li.selectFirst("span.job-search-card__location");
        String location = locationEl != null ? locationEl.text().trim() : null;

        // Clean up URL — remove tracking params, keep canonical form
        String cleanUrl = link.absUrl("href").replaceAll("\\?.*", "");

        JobPosting job = new JobPosting();
        job.setJobId("linkedin-" + jobId);
        job.setTitle(titleEl.text().trim());
        job.setCompany(company);
        job.setLocation(location);
        job.setUrl(cleanUrl);
        job.setSource("LinkedIn");
        job.setSalary(null);
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }
    private String extractJobId(String url) {
        Matcher m = JOB_ID_PATTERN.matcher(url);
        return m.find() ? m.group(1) : null;
    }
}

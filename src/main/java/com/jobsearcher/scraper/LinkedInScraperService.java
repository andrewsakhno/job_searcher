package com.jobsearcher.scraper;

import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
public class LinkedInScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(LinkedInScraperService.class);
    // Modified pattern to match the text before "?" which represents the job ID in the provided format
    // e.g., https://pl.linkedin.com/jobs/view/java-developer-freelance-at-netguru-4399856815
    private static final Pattern JOB_ID_PATTERN = Pattern.compile("/jobs/view/([^/?]+)");

    private final JobSearcherProperties properties;

    public LinkedInScraperService(JobSearcherProperties properties) {
        this.properties = properties;
    }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getLinkedin();
        if (!config.isEnabled()) return List.of();

        List<JobPosting> all = new ArrayList<>();
        for (String url : config.getUrls()) {
            all.addAll(scrapeUrl(url));
        }
        return all;
    }

    private List<JobPosting> scrapeUrl(String searchUrl) {
        try {
            Document doc = Jsoup.connect(searchUrl)
                    .userAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .timeout(30_000)
                    .get();

            Elements cards = doc.select("li");

            int maxAgeDays = properties.getScrapers().getLinkedin().getMaxAgeDays();
            List<JobPosting> result = cards.stream()
                    .map(li -> parseCard(li, maxAgeDays))
                    .filter(Objects::nonNull)
                    .collect(Collectors.toList());

            if (result.size() < cards.size()) {
                log.debug("LinkedIn [{}]: parsed {}/{} <li> elements (skipped {})",
                        searchUrl, result.size(), cards.size(), cards.size() - result.size());
            }

            for (JobPosting job : result) {
                job.setDescription(fetchDescription(job.getUrl()));
            }

            log.info("LinkedIn [{}]: {} jobs", searchUrl, result.size());
            return result;

        } catch (Exception e) {
            log.error("LinkedIn: failed to scrape [{}]", searchUrl, e);
            return List.of();
        }
    }

    @Override
    public boolean isRefreshAvailable() {
        return true;
    }

    @Override
    public java.util.Optional<JobPosting> fetchSingleJob(String jobId, String url) {
        try {
            Thread.sleep(3000);
            Document doc = Jsoup.connect(url)
                    .userAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .timeout(30_000)
                    .get();

            JobPosting job = new JobPosting();
            job.setUrl(url);

            Element descEl = doc.selectFirst("div.show-more-less-html__markup");
            if (descEl == null) descEl = doc.selectFirst("div.description__text");
            if (descEl != null) job.setDescription(descEl.text());

            String postedLabel = extractPostedLabel(doc);
            if (postedLabel != null) job.setPostedAtLabel(postedLabel);

            Element titleEl = doc.selectFirst("h1.top-card-layout__title");
            if (titleEl == null) titleEl = doc.selectFirst("h1.jobs-unified-top-card__job-title");
            if (titleEl == null) titleEl = doc.selectFirst("h1");
            if (titleEl != null && !titleEl.text().isBlank()) job.setTitle(titleEl.text().trim());

            return java.util.Optional.of(job);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return java.util.Optional.empty();
        } catch (Exception e) {
            log.warn("LinkedIn: failed to refresh job [{}]", url, e);
            return java.util.Optional.empty();
        }
    }

    private String extractPostedLabel(Document doc) {
        Element timeEl = doc.selectFirst("time[datetime]");
        if (timeEl != null && !timeEl.text().isBlank()) return timeEl.text().trim();
        Element spanEl = doc.selectFirst("span.posted-time-ago__text");
        if (spanEl == null) spanEl = doc.selectFirst("span[class*=posted-time-ago]");
        if (spanEl != null && !spanEl.text().isBlank()) return spanEl.text().trim();
        return null;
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
        } catch (IOException e) {
            log.warn("LinkedIn: description fetch failed for [{}]: {}", jobUrl, e.getMessage());
            return "";
        } catch (Exception e) {
            log.warn("LinkedIn: failed to fetch description for [{}]", jobUrl, e);
            return "";
        }
    }

    private JobPosting parseCard(Element li, int maxAgeDays) {
        Element link = li.selectFirst("a.base-card__full-link");
        if (link == null) {
            link = li.selectFirst("a[href*='/jobs/view/']");
        }
        if (link == null || link.absUrl("href").isBlank()) {
            log.debug("LinkedIn: skipping <li> — no job link found");
            return null;
        }
        String jobId = extractJobId(link.absUrl("href"));
        if (jobId == null) {
            log.debug("LinkedIn: skipping card — could not extract jobId from url={}", link.absUrl("href"));
            return null;
        }

        String postedLabel = null;
        Element timeEl = li.selectFirst("time[datetime]");
        if (timeEl != null) {
            String labelText = timeEl.text().trim();
            if (!labelText.isBlank()) postedLabel = labelText;
            if (maxAgeDays > 0) {
                String dateStr = timeEl.attr("datetime");
                try {
                    LocalDate postedDate = LocalDate.parse(dateStr);
                    LocalDate cutoff = LocalDate.now().minusDays(maxAgeDays);
                    if (postedDate.isBefore(cutoff)) {
                        log.debug("LinkedIn: skipping card {} — posted {} is older than {} days", jobId, postedDate, maxAgeDays);
                        return null;
                    }
                } catch (Exception e) {
                    log.debug("LinkedIn: could not parse date '{}' for {}, including anyway", dateStr, jobId);
                }
            }
        }

        Element titleEl = li.selectFirst("h3.base-search-card__title");
        if (titleEl == null || titleEl.text().trim().isBlank()) {
            log.debug("LinkedIn: skipping card {} — missing title", jobId);
            return null;
        }
        Element companyEl = li.selectFirst("h4.base-search-card__subtitle");
        String company = companyEl != null ? companyEl.text().trim() : null;

        Element locationEl = li.selectFirst("span.job-search-card__location");
        String locationRaw = locationEl != null ? locationEl.text().trim() : null;
        List<String> locations = LocationParser.parse(locationRaw);

        // Clean up URL — remove tracking params, keep canonical form
        String cleanUrl = link.absUrl("href").replaceAll("\\?.*", "");

        JobPosting job = new JobPosting();
        job.setJobId("linkedin-" + jobId);
        job.setTitle(titleEl.text().trim());
        job.setCompany(company);
        job.setLocations(locations);
        job.setUrl(cleanUrl);
        job.setSource("LinkedIn");
        job.setSalary(null);
        job.setPostedAtLabel(postedLabel);
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }
    private String extractJobId(String url) {
        Matcher m = JOB_ID_PATTERN.matcher(url);
        return m.find() ? m.group(1) : null;
    }
}

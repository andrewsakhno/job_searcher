package com.jobsearcher.scraper;

import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JobType;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.parser.Parser;
import org.jsoup.select.Elements;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Scraper for weworkremotely.com — pulls the site's public RSS feeds (no API key, no login).
 * Each feed is a category (e.g. "remote-programming-jobs"); already IT-scoped, so no extra
 * client-side keyword filtering is applied. Item titles follow "{Company}: {Position}".
 */
@Service
public class WeWorkRemotelyScraperService implements JobScraper {

    private static final Logger log = LoggerFactory.getLogger(WeWorkRemotelyScraperService.class);
    private static final String BASE_URL = "https://weworkremotely.com";
    private static final String DEFAULT_URL = BASE_URL + "/categories/remote-programming-jobs.rss";

    private final JobSearcherProperties properties;
    private final RestTemplate restTemplate;

    public WeWorkRemotelyScraperService(JobSearcherProperties properties, RestTemplate restTemplate) {
        this.properties = properties;
        this.restTemplate = restTemplate;
    }

    @Override
    public String getName() { return "WeWorkRemotely"; }

    @Override
    public List<JobPosting> fetchJobs() {
        JobSearcherProperties.ScraperConfig config = properties.getScrapers().getWeworkremotely();
        if (!config.isEnabled()) return List.of();

        List<String> urls = config.getUrls().isEmpty() ? List.of(DEFAULT_URL) : config.getUrls();

        List<JobPosting> result = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();

        for (String url : urls) {
            String xml = fetch(url);
            if (xml == null) continue;

            Elements items;
            try {
                Document doc = Jsoup.parse(xml, "", Parser.xmlParser());
                items = doc.select("item");
            } catch (Exception e) {
                log.error("WeWorkRemotely: failed to parse RSS [{}]", url, e);
                continue;
            }

            int parsed = 0;
            for (Element item : items) {
                JobPosting job = parseItem(item);
                if (job != null && seenIds.add(job.getJobId())) {
                    result.add(job);
                    parsed++;
                }
            }
            log.info("WeWorkRemotely: [{}] → {} jobs", url, parsed);
        }

        log.info("WeWorkRemotely: total {} jobs across {} feeds", result.size(), urls.size());
        return result;
    }

    private String fetch(String url) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36");
            headers.set("Accept", "application/rss+xml, application/xml, text/xml");

            ResponseEntity<String> resp = restTemplate.exchange(
                    url, HttpMethod.GET, new HttpEntity<>(headers), String.class);

            if (!resp.getStatusCode().is2xxSuccessful() || resp.getBody() == null) {
                log.warn("WeWorkRemotely: HTTP {} for [{}]", resp.getStatusCode(), url);
                return null;
            }
            return resp.getBody();

        } catch (Exception e) {
            log.error("WeWorkRemotely: failed to fetch [{}]", url, e);
            return null;
        }
    }

    private JobPosting parseItem(Element item) {
        Element linkEl = item.selectFirst("link");
        Element titleEl = item.selectFirst("title");
        if (linkEl == null || titleEl == null) return null;

        String link = linkEl.text().trim();
        String rawTitle = titleEl.text().trim();
        if (link.isBlank() || rawTitle.isBlank()) return null;

        String slug = link.replaceFirst(".*/remote-jobs/", "").replaceAll("/$", "");
        if (slug.isBlank()) return null;

        String company = null;
        String title = rawTitle;
        int sep = rawTitle.indexOf(": ");
        if (sep > 0) {
            company = rawTitle.substring(0, sep).trim();
            title = rawTitle.substring(sep + 2).trim();
        }

        Element regionEl = item.selectFirst("region");
        String region = regionEl != null ? regionEl.text().trim() : "";
        List<String> locations = region.isBlank() || region.toLowerCase().contains("anywhere")
                ? List.of("Remote")
                : List.of("Remote", region);

        Element categoryEl = item.selectFirst("category");
        String skills = categoryEl != null && !categoryEl.text().isBlank() ? categoryEl.text().trim() : null;

        Element descEl = item.selectFirst("description");
        String description = descEl != null ? descEl.text().trim() : null;
        if (description != null && description.isBlank()) description = null;

        JobPosting job = new JobPosting();
        job.setJobId("weworkremotely-" + slug);
        job.setTitle(title);
        job.setCompany(company);
        job.setLocations(locations);
        job.setUrl(link);
        job.setSource("WeWorkRemotely");
        job.setSkills(skills);
        job.setDescription(description);
        job.setJobType(JobType.VACANCY);
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }
}

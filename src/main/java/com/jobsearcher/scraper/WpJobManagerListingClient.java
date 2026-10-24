package com.jobsearcher.scraper;

import com.fasterxml.jackson.databind.JsonNode;
import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JobType;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Shared fetcher for job boards running the WordPress "WP Job Manager" plugin (Jobify-style theme).
 * Uses the plugin's public AJAX endpoint {@code /jm-ajax/get_listings/} which returns JSON with a
 * rendered {@code html} fragment of {@code li.job_listing} cards plus {@code max_num_pages}.
 * Filters (search_categories[], filter_job_type[], search_keywords) are passed in the configured URL;
 * {@code per_page}/{@code page} are appended here. Featured listings are pinned to page 1 regardless
 * of age, so paging stops only when a whole page yields nothing within {@code maxAgeDays}.
 */
@Component
public class WpJobManagerListingClient {

    private static final Logger log = LoggerFactory.getLogger(WpJobManagerListingClient.class);
    private static final int PER_PAGE = 50;
    private static final int MAX_PAGES = 10;
    private static final String TAG_CLASS_PREFIX = "job_listing_tag-";
    private static final String CARD_ID_PREFIX = "job_listing-";
    private static final String REMOTE = "Remote";

    private final ScraperHttpClient http;

    public WpJobManagerListingClient(ScraperHttpClient http) {
        this.http = http;
    }

    public List<JobPosting> fetchJobs(WpJobManagerSite site, JobSearcherProperties.ScraperConfig config) {
        if (!config.isEnabled()) return List.of();

        List<String> urls = config.getUrls().isEmpty() ? List.of(site.defaultListingUrl()) : config.getUrls();
        LocalDate today = LocalDate.now();
        LocalDate cutoff = config.getMaxAgeDays() > 0 ? today.minusDays(config.getMaxAgeDays()) : null;

        List<JobPosting> result = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();

        for (String url : urls) {
            int parsed = 0;
            for (int page = 1; page <= MAX_PAGES; page++) {
                JsonNode body = fetch(site, url, page);
                if (body == null) break;

                int fresh = 0;
                for (Element card : Jsoup.parseBodyFragment(body.path("html").asText("")).select("li.job_listing")) {
                    JobPosting job = parseCard(site, card, today, cutoff);
                    if (job == null) continue;
                    fresh++;
                    if (seenIds.add(job.getJobId())) {
                        result.add(job);
                        parsed++;
                    }
                }
                if (fresh == 0 || page >= body.path("max_num_pages").asInt(1)) break;
            }
            log.info("{}: [{}] → {} jobs", site.name(), url, parsed);
        }

        log.info("{}: total {} jobs across {} URLs", site.name(), result.size(), urls.size());
        return result;
    }

    private JsonNode fetch(WpJobManagerSite site, String url, int page) {
        String pagedUrl = url + (url.contains("?") ? "&" : "?") + "per_page=" + PER_PAGE + "&page=" + page;
        JsonNode node = http.getJson(site.name(), pagedUrl);
        return node != null && node.path("found_jobs").asBoolean(false) ? node : null;
    }

    private JobPosting parseCard(WpJobManagerSite site, Element card, LocalDate today, LocalDate cutoff) {
        String link = card.attr("data-href").trim();
        Element titleEl = card.selectFirst(".job_listing-title");
        String postId = card.id().replace(CARD_ID_PREFIX, "");
        if (link.isBlank() || titleEl == null || titleEl.text().isBlank() || postId.isBlank()) return null;

        Element dateEl = card.selectFirst(".job_listing-date");
        String dateLabel = dateEl != null ? dateEl.text().trim() : null;
        Optional<LocalDate> posted = PostedDateLabelParser.parse(dateLabel, today);
        if (PostedDateLabelParser.isOlderThan(posted, cutoff)) return null;

        Element companyEl = card.selectFirst(".job_listing-company strong");
        Element locationEl = card.selectFirst(".job_listing-location");
        String location = locationEl != null ? locationEl.text().trim() : "";

        List<String> locations = new ArrayList<>();
        locations.add(REMOTE);
        if (!location.isBlank() && !location.equalsIgnoreCase(REMOTE)) locations.add(location);

        Set<String> tags = new LinkedHashSet<>();
        for (String cls : card.classNames()) {
            if (cls.startsWith(TAG_CLASS_PREFIX)) tags.add(cls.substring(TAG_CLASS_PREFIX.length()));
        }

        JobPosting job = new JobPosting();
        job.setJobId(site.idPrefix() + "-" + postId);
        job.setTitle(titleEl.text().trim());
        job.setCompany(companyEl != null && !companyEl.text().isBlank() ? companyEl.text().trim() : null);
        job.setLocations(locations);
        job.setUrl(link);
        job.setSource(site.name());
        job.setSkills(tags.isEmpty() ? null : String.join(",", tags));
        job.setPostedAtLabel(dateLabel);
        job.setJobType(JobType.VACANCY);
        job.setDiscoveredAt(LocalDateTime.now());
        job.setNotified(false);
        return job;
    }
}

package com.jobsearcher.service;

import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.scraper.LocationParser;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns LinkedIn job data scraped through the Chrome extension bridge (search cards, job-detail pages)
 * into {@code job_postings} rows. Uses the same {@code source}/{@code jobId} convention as
 * {@code LinkedInScraperService} ("LinkedIn", "linkedin-{id}") so both ingestion paths dedupe against
 * each other.
 */
@Service
public class LinkedinJobIngestionService {

    public static final String SOURCE = "LinkedIn";
    public static final String JOB_ID_PREFIX = "linkedin-";
    private static final String CANONICAL_URL_FORMAT = "https://www.linkedin.com/jobs/view/%s/";

    /** {@code job_postings.recruiter} is a plain varchar(255). */
    private static final int MAX_RECRUITER_LENGTH = 255;

    private static final Pattern CURRENT_JOB_ID = Pattern.compile("currentJobId=(\\d+)");
    private static final Pattern VIEW_URL_ID = Pattern.compile("jobs/view/(?:[^/?#]*?-)?(\\d+)");
    private static final Pattern BARE_ID = Pattern.compile("^(?:linkedin-)?(\\d+)$");

    private final JobPostingManager jobPostingManager;

    public LinkedinJobIngestionService(JobPostingManager jobPostingManager) {
        this.jobPostingManager = jobPostingManager;
    }

    /** Accepts "123", "linkedin-123", a /jobs/view/ URL or a search URL carrying currentJobId; empty when no id is found. */
    public Optional<String> extractNumericId(String jobIdOrUrl) {
        if (jobIdOrUrl == null) return Optional.empty();
        String trimmed = jobIdOrUrl.trim();
        for (Pattern p : new Pattern[]{BARE_ID, CURRENT_JOB_ID, VIEW_URL_ID}) {
            Matcher m = p.matcher(trimmed);
            if (m.find()) return Optional.of(m.group(1));
        }
        return Optional.empty();
    }

    public String canonicalUrl(String numericId) {
        return CANONICAL_URL_FORMAT.formatted(numericId);
    }

    /** Upserts one search-result card; returns the persisted row's jobId plus whether it was created or updated. */
    public Map<String, Object> upsertSearchResult(Map<String, Object> card) {
        String numericId = extractNumericId(str(card, "jobId")).orElse(null);
        String title = str(card, "title");
        if (numericId == null || title == null) {
            return Map.of("saved", false, "reason", "card has no id or title");
        }
        JobPosting fresh = new JobPosting();
        fresh.setJobId(JOB_ID_PREFIX + numericId);
        fresh.setTitle(title);
        fresh.setCompany(str(card, "company"));
        fresh.setLocations(LocationParser.parse(str(card, "location")));
        fresh.setUrl(canonicalUrl(numericId));
        fresh.setPostedAtLabel(str(card, "postedTimeAgo"));
        return persist(fresh);
    }

    /**
     * Writes scraped detail-page data onto the posting, creating it first when unknown. The description
     * is the page's plain text plus a trailing criteria block (seniority, employment type, ...), since
     * {@code job_postings} has no dedicated columns for those.
     */
    public Map<String, Object> upsertDetails(String numericId, Map<String, Object> details) {
        JobPosting fresh = new JobPosting();
        fresh.setJobId(JOB_ID_PREFIX + numericId);
        fresh.setTitle(str(details, "title"));
        fresh.setCompany(str(details, "company"));
        String location = str(details, "location");
        if (location != null) fresh.setLocations(LocationParser.parse(location));
        fresh.setUrl(canonicalUrl(numericId));
        fresh.setDescription(buildDescription(details));
        fresh.setRecruiter(formatRecruiter(details.get("recruiter")));
        return persist(fresh);
    }

    public Optional<JobPosting> setRecommended(String numericId, boolean recommended) {
        return jobPostingManager.findByJobId(JOB_ID_PREFIX + numericId).map(job -> {
            job.setRecommended(recommended);
            job.setLastModifiedAt(LocalDateTime.now());
            return jobPostingManager.save(job);
        });
    }

    private Map<String, Object> persist(JobPosting fresh) {
        Optional<JobPosting> existing = jobPostingManager.findByJobId(fresh.getJobId());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("saved", true);
        out.put("jobId", fresh.getJobId());
        if (existing.isPresent()) {
            JobPosting job = existing.get();
            // refreshJobInPlace overwrites title unconditionally — keep the stored one when the scrape had none.
            if (fresh.getTitle() == null) fresh.setTitle(job.getTitle());
            if (fresh.getRecruiter() != null) job.setRecruiter(fresh.getRecruiter());
            JobPosting saved = jobPostingManager.refreshJobInPlace(job, fresh);
            out.put("id", saved.getId());
            out.put("status", "updated");
        } else {
            if (fresh.getTitle() == null) {
                return Map.of("saved", false, "jobId", fresh.getJobId(), "reason", "unknown posting and no title scraped");
            }
            fresh.setSource(SOURCE);
            fresh.setDiscoveredAt(LocalDateTime.now());
            fresh.setNotified(false);
            JobPosting saved = jobPostingManager.save(fresh);
            out.put("id", saved.getId());
            out.put("status", "created");
        }
        return out;
    }

    private String buildDescription(Map<String, Object> details) {
        String text = str(details, "descriptionText");
        if (text == null) return null;
        StringBuilder sb = new StringBuilder(text);
        StringBuilder criteria = new StringBuilder();
        appendCriterion(criteria, "Seniority level", str(details, "seniorityLevel"));
        appendCriterion(criteria, "Employment type", str(details, "employmentType"));
        appendCriterion(criteria, "Job function", str(details, "jobFunction"));
        appendCriterion(criteria, "Industries", str(details, "industries"));
        appendCriterion(criteria, "Applicants", str(details, "applicantCount"));
        if (!criteria.isEmpty()) sb.append("\n\n---\n").append(criteria);
        return sb.toString();
    }

    private void appendCriterion(StringBuilder sb, String label, String value) {
        if (value != null) sb.append(label).append(": ").append(value).append('\n');
    }

    private String formatRecruiter(Object recruiter) {
        if (!(recruiter instanceof Map<?, ?> r)) return null;
        String name = str(r, "name");
        if (name == null) return null;
        String title = str(r, "title");
        String profileUrl = str(r, "profileUrl");
        String formatted = name + (title != null ? " - " + title : "") + (profileUrl != null ? " (" + profileUrl + ")" : "");
        return formatted.length() > MAX_RECRUITER_LENGTH ? formatted.substring(0, MAX_RECRUITER_LENGTH) : formatted;
    }

    private static String str(Map<?, ?> map, String key) {
        return map.get(key) instanceof String s && !s.isBlank() ? s.trim() : null;
    }
}

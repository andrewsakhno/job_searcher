package com.jobsearcher.service;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stateless parser for LinkedIn "job alert" digest emails (sender
 * {@value #JOB_ALERT_SENDER}) — turns the raw plain-text {@code bodyText} of such a digest into a list
 * of structured {@link ParsedJob} entries so the {@code /applications} "Вся почта" preview can render
 * clean job cards instead of a wall of text and tracking URLs.
 *
 * <p>Pure function / no state. A digest body is a run of blocks separated by a line of dashes; each
 * block is {@code title / company / location}, an optional badge line ("This company is actively
 * hiring" or "N connection(s)"), then a {@code View job: <url>} line whose URL carries the numeric
 * LinkedIn job id under {@code /jobs/view/<id>/} (or {@code /comm/jobs/view/<id>/} — same id, the rest
 * of the query string is tracking noise). Header lines before the first block ("Your job alert for …")
 * and everything from "See all jobs on LinkedIn" / "This email was intended for" onward are ignored.
 * The extracted id matches {@code LinkedInScraperService}'s own {@code "linkedin-" + id} convention, so
 * callers can cross-check it against {@code job_postings}.
 */
@Service
public class LinkedInJobAlertParser {

    /** LinkedIn's job-alert digest sender address. */
    public static final String JOB_ALERT_SENDER = "jobalerts-noreply@linkedin.com";

    private static final String VIEW_JOB_PREFIX = "View job:";
    private static final String HIRING_BADGE_TEXT = "this company is actively hiring";
    private static final Pattern JOB_ID_PATTERN = Pattern.compile("/jobs/view/(\\d+)");
    private static final Pattern CONNECTION_PATTERN = Pattern.compile("(?i)^\\d+\\s+connections?$");

    /** One parsed job block. {@code badge} is {@code "hiring"}, {@code "connection"}, or {@code null}. */
    public record ParsedJob(String title, String company, String location, String badge, String linkedinJobId) {}

    /**
     * Narrow detection: true only when the message is from {@value #JOB_ALERT_SENDER} and its body
     * actually contains "View job:" lines — so unrelated LinkedIn mail never triggers digest rendering.
     */
    public boolean isJobAlert(String senderEmail, String bodyText) {
        return senderEmail != null && senderEmail.toLowerCase().contains(JOB_ALERT_SENDER)
                && bodyText != null && bodyText.contains(VIEW_JOB_PREFIX);
    }

    /** Parses a digest body into its job blocks (empty list on null/blank/unparseable input). */
    public List<ParsedJob> parse(String bodyText) {
        List<ParsedJob> jobs = new ArrayList<>();
        if (bodyText == null || bodyText.isBlank()) return jobs;

        // Buffer of the non-empty lines seen since the last block boundary; a "View job:" line closes
        // a block and consumes the buffer (its last few lines are the job's fields).
        List<String> buffer = new ArrayList<>();
        for (String raw : bodyText.split("\\R")) {
            String line = raw.strip();
            if (line.isEmpty()) continue;
            if (isDigestEnd(line)) break;
            if (isSeparator(line)) { buffer.clear(); continue; }
            if (line.startsWith(VIEW_JOB_PREFIX)) {
                ParsedJob job = buildJob(buffer, line);
                if (job != null) jobs.add(job);
                buffer.clear();
                continue;
            }
            buffer.add(line);
        }
        return jobs;
    }

    private ParsedJob buildJob(List<String> buffer, String viewJobLine) {
        String id = extractJobId(viewJobLine);
        if (id == null) return null;

        List<String> lines = new ArrayList<>(buffer);
        String badge = null;
        if (!lines.isEmpty()) {
            String detected = detectBadge(lines.get(lines.size() - 1));
            if (detected != null) {
                badge = detected;
                lines.remove(lines.size() - 1);
            }
        }
        // The three lines immediately preceding the badge/View-job line are title/company/location;
        // anything earlier (only in the first block) is the digest header and is dropped.
        if (lines.size() < 3) return null;
        int n = lines.size();
        return new ParsedJob(lines.get(n - 3), lines.get(n - 2), lines.get(n - 1), badge, id);
    }

    private String detectBadge(String line) {
        if (line.toLowerCase().equals(HIRING_BADGE_TEXT)) return "hiring";
        if (CONNECTION_PATTERN.matcher(line).matches()) return "connection";
        return null;
    }

    private String extractJobId(String line) {
        Matcher m = JOB_ID_PATTERN.matcher(line);
        return m.find() ? m.group(1) : null;
    }

    private boolean isSeparator(String line) {
        return line.length() >= 3 && line.chars().allMatch(c -> c == '-');
    }

    private boolean isDigestEnd(String line) {
        return line.startsWith("See all jobs on LinkedIn") || line.startsWith("This email was intended for");
    }
}

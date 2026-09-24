package com.jobsearcher.util;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Normalizes a vacancy URL for cross-source duplicate detection (see
 * {@code JobPostingRepository.findUrlCandidatesByHostPath} and
 * {@code JobSearchAgentService.resolveDuplicateOf}).
 *
 * <p>Two normalization levels are exposed because a single one can't safely serve both roles the
 * dedup pipeline needs:
 * <ul>
 *   <li>{@link #hostPathKey} drops the entire query string — cheap, index-friendly, used only to
 *   pull a small <em>candidate</em> set out of the DB (rows that plausibly point at the same
 *   page).</li>
 *   <li>{@link #canonicalize} is the actual equality check applied to that candidate set: it
 *   strips only known tracking parameters (utm_*, fbclid, gclid, ...) and keeps everything else,
 *   sorted, because several ATSes (Greenhouse's {@code gh_jid}, Indeed's {@code jk}, ...) encode
 *   the one thing that actually distinguishes two postings — the job ID — in the query string
 *   itself. Treating {@link #hostPathKey} as the final answer (the previous behavior) collapsed
 *   every posting on a shared apply host (e.g. every CoreWeave/Greenhouse job into
 *   {@code coreweave.com/careers/job}) into false-positive duplicates.</li>
 * </ul>
 */
public final class UrlCanonicalizer {

    private static final Set<String> TRACKING_PARAM_NAMES = Set.of(
            "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content", "utm_id",
            "fbclid", "gclid", "msclkid", "dclid", "yclid",
            "mc_cid", "mc_eid", "_ga", "ref", "igshid", "spm", "mkt_tok");

    private UrlCanonicalizer() {}

    /** Host+path only, lower-cased, no query/fragment, no trailing slash — a cheap DB-side prefilter, never the final duplicate decision. */
    public static String hostPathKey(String url) {
        if (url == null) return null;
        String noFragment = cut(url, '#');
        String noQuery = cut(noFragment, '?');
        return stripTrailingSlashes(noQuery).toLowerCase();
    }

    /** Host+path (lower-cased) plus every non-tracking query parameter, sorted — the actual equality key for duplicate detection. */
    public static String canonicalize(String url) {
        if (url == null) return null;
        String noFragment = cut(url, '#');
        int qIdx = noFragment.indexOf('?');
        String base = stripTrailingSlashes(qIdx < 0 ? noFragment : noFragment.substring(0, qIdx)).toLowerCase();
        if (qIdx < 0 || qIdx == noFragment.length() - 1) return base;

        String query = noFragment.substring(qIdx + 1);
        String keptParams = Arrays.stream(query.split("&"))
                .filter(pair -> !pair.isBlank())
                .filter(pair -> !TRACKING_PARAM_NAMES.contains(paramName(pair).toLowerCase()))
                .sorted()
                .collect(Collectors.joining("&"));

        return keptParams.isEmpty() ? base : base + "?" + keptParams;
    }

    private static String paramName(String pair) {
        int eq = pair.indexOf('=');
        return eq < 0 ? pair : pair.substring(0, eq);
    }

    private static String cut(String s, char at) {
        int idx = s.indexOf(at);
        return idx < 0 ? s : s.substring(0, idx);
    }

    private static String stripTrailingSlashes(String s) {
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '/') end--;
        return s.substring(0, end);
    }
}

package com.jobsearcher.service;

import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Maps a vacancy's application-page host to a shared ATS platform name (e.g. every
 * {@code *.greenhouse.io} host becomes {@code "greenhouse"}) so one recorded {@link
 * com.jobsearcher.model.ApplyFlow} can replay across every company hosted on that platform instead of
 * being keyed to one company's own subdomain. A host matching none of the known suffixes falls back to
 * the raw host itself — the flow still works, it just isn't shared across companies.
 *
 * <p>Deliberately a static suffix table, not DOM/form fingerprinting — the handful of platforms below
 * carry the large majority of ATS traffic, and a fingerprinting heuristic is real added complexity with
 * no request behind it yet.
 */
@Component
public class AtsPlatformDetector {

    private static final Map<String, String> HOST_SUFFIX_TO_PLATFORM = new LinkedHashMap<>();
    static {
        HOST_SUFFIX_TO_PLATFORM.put("greenhouse.io", "greenhouse");
        HOST_SUFFIX_TO_PLATFORM.put("lever.co", "lever");
        HOST_SUFFIX_TO_PLATFORM.put("myworkdayjobs.com", "workday");
        HOST_SUFFIX_TO_PLATFORM.put("ashbyhq.com", "ashby");
        HOST_SUFFIX_TO_PLATFORM.put("icims.com", "icims");
        HOST_SUFFIX_TO_PLATFORM.put("smartrecruiters.com", "smartrecruiters");
        HOST_SUFFIX_TO_PLATFORM.put("workable.com", "workable");
        HOST_SUFFIX_TO_PLATFORM.put("taleo.net", "taleo");
        HOST_SUFFIX_TO_PLATFORM.put("bamboohr.com", "bamboohr");
        HOST_SUFFIX_TO_PLATFORM.put("jobvite.com", "jobvite");
        HOST_SUFFIX_TO_PLATFORM.put("breezy.hr", "breezy");
        HOST_SUFFIX_TO_PLATFORM.put("successfactors.com", "successfactors");
        HOST_SUFFIX_TO_PLATFORM.put("recruitee.com", "recruitee");
        HOST_SUFFIX_TO_PLATFORM.put("teamtailor.com", "teamtailor");
        HOST_SUFFIX_TO_PLATFORM.put("personio.com", "personio");
    }

    /** Known ATS platform for this host, or {@code null} if none of the known suffixes match. */
    public String detectKnownPlatform(String host) {
        if (host == null || host.isBlank()) return null;
        String lower = host.toLowerCase();
        for (Map.Entry<String, String> entry : HOST_SUFFIX_TO_PLATFORM.entrySet()) {
            if (lower.equals(entry.getKey()) || lower.endsWith("." + entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    /** {@link #detectKnownPlatform(String)}, falling back to the raw host itself so every domain still resolves to a usable, if unshared, platform key. */
    public String resolvePlatformKey(String host) {
        String known = detectKnownPlatform(host);
        return known != null ? known : (host == null ? "" : host.toLowerCase());
    }
}

package com.jobsearcher.service;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
public class SkillGapService {

    public record SkillCount(String skill, long count) {}

    public record GapResult(List<SkillCount> missing, List<SkillCount> covered) {}

    public GapResult compute(List<String> skillTokens, String candidateSkillsCsv) {
        Set<String> candidateSkills = parseCsv(candidateSkillsCsv);

        List<SkillCount> missing = new ArrayList<>();
        List<SkillCount> covered = new ArrayList<>();
        for (SkillCount skillCount : frequency(skillTokens)) {
            if (candidateSkills.contains(skillCount.skill())) {
                covered.add(skillCount);
            } else {
                missing.add(skillCount);
            }
        }

        return new GapResult(missing, covered);
    }

    // Normalizes and counts occurrences of each skill token, sorted by count desc.
    public List<SkillCount> frequency(List<String> skillTokens) {
        Map<String, Long> frequency = new LinkedHashMap<>();
        for (String token : skillTokens) {
            String normalized = normalize(token);
            if (normalized.isEmpty()) continue;
            frequency.merge(normalized, 1L, Long::sum);
        }

        List<SkillCount> result = new ArrayList<>();
        for (Map.Entry<String, Long> entry : frequency.entrySet()) {
            result.add(new SkillCount(entry.getKey(), entry.getValue()));
        }
        result.sort(Comparator.comparingLong(SkillCount::count).reversed());
        return result;
    }

    private Set<String> parseCsv(String csv) {
        Set<String> result = new HashSet<>();
        if (csv == null || csv.isBlank()) return result;
        for (String token : csv.split(",")) {
            String normalized = normalize(token);
            if (!normalized.isEmpty()) result.add(normalized);
        }
        return result;
    }

    // Skill tokens carry an arbitrary proficiency/type suffix after the last colon
    // (e.g. "java:advanced", "docker:nth", "english:c1") — skill names never contain
    // a colon themselves, so stripping after the last one is always safe.
    private String normalize(String token) {
        if (token == null) return "";
        String trimmed = token.trim();
        int lastColon = trimmed.lastIndexOf(':');
        String stripped = lastColon >= 0 ? trimmed.substring(0, lastColon) : trimmed;
        return stripped.trim().toLowerCase(Locale.ROOT);
    }
}

package com.jobsearcher.service;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
public class SkillGapService {

    /** One skill token demanded by one posting — {@code jobTitle}/{@code jobDescription} are null for a synthetic/manual token source with no backing posting. */
    public record SkillOccurrence(String skill, String jobTitle, String jobDescription) {}

    /** {@code jobTitle}/{@code jobDescription} come from whichever posting demanding this skill sorts first in the input passed to {@link #frequency} — callers order newest-first so this lands on the most recently discovered posting. Null if no occurrence carried them. */
    public record SkillCount(String skill, long count, String jobTitle, String jobDescription) {}

    public record GapResult(List<SkillCount> missing, List<SkillCount> covered) {}

    public GapResult compute(List<SkillOccurrence> occurrences, Collection<String> candidateSkillNames) {
        Set<String> candidateSkills = normalizeAll(candidateSkillNames);

        List<SkillCount> missing = new ArrayList<>();
        List<SkillCount> covered = new ArrayList<>();
        for (SkillCount skillCount : frequency(occurrences)) {
            if (candidateSkills.contains(skillCount.skill())) {
                covered.add(skillCount);
            } else {
                missing.add(skillCount);
            }
        }

        return new GapResult(missing, covered);
    }

    // Normalizes and counts occurrences of each skill token, sorted by count desc.
    public List<SkillCount> frequency(List<SkillOccurrence> occurrences) {
        Map<String, Long> frequency = new LinkedHashMap<>();
        Map<String, String> titleBySkill = new LinkedHashMap<>();
        Map<String, String> descriptionBySkill = new LinkedHashMap<>();
        for (SkillOccurrence occurrence : occurrences) {
            String normalized = normalize(occurrence.skill());
            if (normalized.isEmpty()) continue;
            frequency.merge(normalized, 1L, Long::sum);
            if (!titleBySkill.containsKey(normalized)) {
                titleBySkill.put(normalized, occurrence.jobTitle());
                descriptionBySkill.put(normalized, occurrence.jobDescription());
            }
        }

        List<SkillCount> result = new ArrayList<>();
        for (Map.Entry<String, Long> entry : frequency.entrySet()) {
            String skill = entry.getKey();
            result.add(new SkillCount(skill, entry.getValue(), titleBySkill.get(skill), descriptionBySkill.get(skill)));
        }
        result.sort(Comparator.comparingLong(SkillCount::count).reversed());
        return result;
    }

    private Set<String> normalizeAll(Collection<String> skillNames) {
        Set<String> result = new HashSet<>();
        if (skillNames == null) return result;
        for (String token : skillNames) {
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

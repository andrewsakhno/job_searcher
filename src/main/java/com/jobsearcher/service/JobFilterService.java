package com.jobsearcher.service;

import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
public class JobFilterService {

    private static final Logger log = LoggerFactory.getLogger(JobFilterService.class);

    private final JobSearcherProperties properties;

    public JobFilterService(JobSearcherProperties properties) {
        this.properties = properties;
    }

    public List<JobPosting> filterAll(List<JobPosting> jobs, String scraperName) {
        var search = properties.getSearch();
        log.debug("[{}] filter params: grabAll={}, filter='{}', locations={}, skills={}",
                scraperName, search.isGrabAll(), search.getFilter(),
                search.getLocations(), search.getSkills());
        List<JobPosting> result = jobs.stream().filter(this::shouldInclude).toList();
        log.debug("[{}] filter: {}/{} passed", scraperName, result.size(), jobs.size());
        return result;
    }

    public boolean shouldInclude(JobPosting job) {
        if (properties.getSearch().isGrabAll()) {
            return true;
        }
        boolean filterOk   = matchesFilter(job);
        boolean locationOk = matchesLocation(job.getLocation());
        boolean skillsOk   = matchesSkills(job.getSkills());
        boolean include = filterOk && locationOk && skillsOk;
        if (!include) {
            String reason = !filterOk ? "title/company/skills filter" : !locationOk ? "location" : "skills";
            log.debug("Excluded '{}' @ {} — {}", job.getTitle(), job.getCompany(), reason);
        }
        return include;
    }

    private boolean matchesFilter(JobPosting job) {
        List<String> tokens = parseValidTokens(properties.getSearch().getFilter());
        if (tokens.isEmpty()) return true;

        List<String> included = tokens.stream()
                .filter(t -> !t.startsWith("-"))
                .map(String::toLowerCase)
                .toList();

        List<String> excluded = tokens.stream()
                .filter(t -> t.startsWith("-"))
                .map(t -> t.substring(1).toLowerCase())
                .filter(s -> !s.isBlank())
                .toList();

        String fullText = Stream.of(job.getTitle(), job.getCompany(), job.getSkills(), job.getLocation())
                .filter(Objects::nonNull)
                .collect(Collectors.joining(" "))
                .toLowerCase();

        if (!excluded.isEmpty() && excluded.stream().anyMatch(term -> matchesWholeWord(fullText, term))) {
            return false;
        }

        return included.isEmpty() || included.stream().anyMatch(term -> matchesWholeWord(fullText, term));
    }

    private static boolean matchesWholeWord(String text, String term) {
        return Pattern.compile("\\b" + Pattern.quote(term) + "\\b", Pattern.UNICODE_CHARACTER_CLASS)
                      .matcher(text)
                      .find();
    }

    private boolean matchesLocation(String location) {
        if (location == null || location.isBlank()) {
            return true;
        }
        List<String> locations = properties.getSearch().getLocations();
        if (locations == null || locations.isEmpty()) {
            return true;
        }

        List<String> included = locations.stream()
                .filter(loc -> !loc.startsWith("-"))
                .map(String::toLowerCase)
                .toList();

        List<String> excluded = locations.stream()
                .filter(loc -> loc.startsWith("-"))
                .map(loc -> loc.substring(1).toLowerCase())
                .toList();

        String lowerCaseLocation = location.toLowerCase();

        if (!excluded.isEmpty() && excluded.stream().anyMatch(lowerCaseLocation::contains)) {
            return false;
        }

        return included.isEmpty() || included.stream().anyMatch(lowerCaseLocation::contains);
    }

    private boolean matchesSkills(String skills) {
        if (skills == null || skills.isBlank()) {
            return true;
        }
        List<String> requiredSkills = properties.getSearch().getSkills();
        if (requiredSkills == null || requiredSkills.isEmpty()) {
            return true;
        }

        List<String> included = requiredSkills.stream()
                .filter(skill -> !skill.startsWith("-"))
                .map(String::toLowerCase)
                .collect(Collectors.toList());

        List<String> excluded = requiredSkills.stream()
                .filter(skill -> skill.startsWith("-"))
                .map(skill -> skill.substring(1).toLowerCase())
                .collect(Collectors.toList());

        String lowerCaseSkills = skills.toLowerCase();

        if (!excluded.isEmpty() && excluded.stream().anyMatch(lowerCaseSkills::contains)) {
            return false;
        }

        return included.isEmpty() || included.stream().allMatch(lowerCaseSkills::contains);
    }

    private static List<String> parseValidTokens(String filterStr) {
        if (filterStr == null || filterStr.isBlank()) return List.of();
        return Arrays.stream(filterStr.split(","))
                .map(String::trim)
                .filter(s -> s.codePoints().anyMatch(Character::isLetterOrDigit))
                .toList();
    }
}

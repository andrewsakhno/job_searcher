package com.jobsearcher.service;

import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.stream.Collectors;

@Service
public class JobFilterService {

    private static final Logger log = LoggerFactory.getLogger(JobFilterService.class);

    private final JobSearcherProperties properties;

    public JobFilterService(JobSearcherProperties properties) {
        this.properties = properties;
    }

    public boolean shouldInclude(JobPosting job) {
        return matchesLocation(job.getLocation()) && matchesSkills(job.getSkills());
    }

    private boolean matchesLocation(String location) {
        if (location == null || location.isBlank()) {
            return true; // No location specified, so we can't filter it out
        }
        List<String> locations = properties.getSearch().getLocations();
        if (locations == null || locations.isEmpty()) {
            return true;
        }

        List<String> included = locations.stream()
                .filter(loc -> !loc.startsWith("-"))
                .map(String::toLowerCase)
                .collect(Collectors.toList());

        List<String> excluded = locations.stream()
                .filter(loc -> loc.startsWith("-"))
                .map(loc -> loc.substring(1).toLowerCase())
                .collect(Collectors.toList());

        String lowerCaseLocation = location.toLowerCase();

        if (!excluded.isEmpty() && excluded.stream().anyMatch(lowerCaseLocation::contains)) {
            return false;
        }

        return included.isEmpty() || included.stream().anyMatch(lowerCaseLocation::contains);
    }

    private boolean matchesSkills(String skills) {
        if (skills == null || skills.isBlank()) {
            return true; // No skills specified, so we can't filter it out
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
}

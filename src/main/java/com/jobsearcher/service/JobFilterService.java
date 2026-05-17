package com.jobsearcher.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.List;

/**
 * Parses and applies job filters from application.yml.
 * Syntax: "word1, word2, word3" (case-insensitive, comma-separated).
 * A job passes if its text contains any of the listed words. Empty filter passes everything.
 */
@Service
public class JobFilterService {

    private static final Logger log = LoggerFactory.getLogger(JobFilterService.class);

    public List<String> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        List<String> terms = Arrays.stream(raw.split(","))
                .map(String::strip)
                .filter(s -> !s.isBlank())
                .map(String::toLowerCase)
                .toList();
        log.info("Job filter terms: {}", terms);
        return terms;
    }

    public boolean matches(String text, List<String> terms) {
        if (terms.isEmpty()) return true;
        String lower = text.toLowerCase();
        return terms.stream().anyMatch(lower::contains);
    }
}

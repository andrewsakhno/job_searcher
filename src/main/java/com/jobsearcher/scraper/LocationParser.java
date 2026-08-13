package com.jobsearcher.scraper;

import java.util.Arrays;
import java.util.List;

public class LocationParser {
    public static List<String> parse(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        return Arrays.stream(raw.split("[,;]"))
                     .map(String::trim)
                     .filter(s -> !s.isBlank())
                     .toList();
    }
}

package com.jobsearcher.scraper;

import java.util.Locale;
import java.util.Set;

/**
 * Shared "is this posting software/engineering-relevant" vocabulary for scrapers whose upstream
 * feed can't be filtered server-side (RemoteOK, Himalayas, InHire, RocketJobs, Flexa). Broadened
 * 2026-09-08 from a literal java/kotlin/spring/backend allow-list, which silently dropped
 * relevant postings (e.g. "Senior Platform Engineer") that never spell out a specific tech-stack
 * keyword in their tags/title/URL slug.
 */
public final class TechRelevance {

    public static final Set<String> TERMS = Set.of(
            "software", "developer", "development", "engineer", "engineering", "programmer",
            "backend", "back-end", "frontend", "front-end", "full-stack", "fullstack",
            "devops", "sre", "site-reliability", "platform-engineer", "architect",
            "java", "kotlin", "spring", "python", "javascript", "typescript", "node", "nodejs",
            "react", "angular", "vue", "golang", "php", "ruby", "rails", "dotnet", ".net",
            "csharp", "c#", "scala", "rust", "swift", "ios", "android", "mobile",
            "cloud", "aws", "azure", "gcp", "kubernetes", "docker",
            "data-engineer", "ml-engineer", "machine-learning", "ai-engineer",
            "qa-engineer", "sdet", "test-automation", "security-engineer", "database", "sql",
            // Russian titles (GeekJob etc.)
            "разработчик", "программист", "инженер", "архитектор", "тестировщик");

    private TechRelevance() {}

    public static boolean matches(String text) {
        if (text == null || text.isBlank()) return false;
        String lower = text.toLowerCase(Locale.ROOT);
        for (String term : TERMS) {
            if (lower.contains(term)) return true;
        }
        return false;
    }
}

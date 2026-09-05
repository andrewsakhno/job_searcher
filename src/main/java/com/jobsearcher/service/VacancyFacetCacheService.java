package com.jobsearcher.service;

import com.jobsearcher.manager.JobPostingManager;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Short-TTL cache in front of {@code JobPostingManager}'s five {@code findDistinct*} facet queries
 * (locations/companies/sources/subSources/skills) — {@code VacanciesController} re-runs all five on
 * every {@code /vacancies} render, including plain pagination clicks, purely to populate the filter
 * dropdowns. Each is a DISTINCT scan (several joined to an element-collection table), and the option
 * list they produce barely changes between requests from the same user — new vacancies arrive via
 * background scrapers, not by the user clicking a page link. Keyed by keyword since every query is
 * itself keyword-scoped.
 */
@Service
public class VacancyFacetCacheService {

    private static final long TTL_MS = 30_000;

    private final JobPostingManager jobPostingManager;

    private record Cached(List<String> value, long at) {}

    private final Map<String, Cached> locationsCache = new ConcurrentHashMap<>();
    private final Map<String, Cached> companiesCache = new ConcurrentHashMap<>();
    private final Map<String, Cached> sourcesCache = new ConcurrentHashMap<>();
    private final Map<String, Cached> subSourcesCache = new ConcurrentHashMap<>();
    private final Map<String, Cached> skillsCache = new ConcurrentHashMap<>();

    public VacancyFacetCacheService(JobPostingManager jobPostingManager) {
        this.jobPostingManager = jobPostingManager;
    }

    public List<String> distinctLocations(String keyword) {
        return cached(locationsCache, keyword, jobPostingManager::findDistinctLocations);
    }

    public List<String> distinctCompanies(String keyword) {
        return cached(companiesCache, keyword, jobPostingManager::findDistinctCompanies);
    }

    public List<String> distinctSources(String keyword) {
        return cached(sourcesCache, keyword, jobPostingManager::findDistinctSources);
    }

    public List<String> distinctSubSources(String keyword) {
        return cached(subSourcesCache, keyword, jobPostingManager::findDistinctSubSources);
    }

    public List<String> distinctSkills(String keyword) {
        return cached(skillsCache, keyword, jobPostingManager::findDistinctSkills);
    }

    private List<String> cached(Map<String, Cached> cache, String keyword, Function<String, List<String>> loader) {
        String key = keyword == null ? "" : keyword;
        Cached existing = cache.get(key);
        long now = System.currentTimeMillis();
        if (existing != null && now - existing.at() < TTL_MS) {
            return existing.value();
        }
        List<String> fresh = loader.apply(key);
        cache.put(key, new Cached(fresh, now));
        return fresh;
    }
}

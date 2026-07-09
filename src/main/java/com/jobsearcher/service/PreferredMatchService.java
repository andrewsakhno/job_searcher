package com.jobsearcher.service;

import com.jobsearcher.manager.FilterStateManager;
import com.jobsearcher.model.JobPosting;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

// Stateless; decides whether a vacancy matches any preferred (Include) filter value —
// shared by VacanciesController (highlight rendering, against currently-selected preferred
// filters) and JobApiController (auto CV-match trigger on search, against ALL stored preferred values).
@Service
public class PreferredMatchService {

    public boolean matches(JobPosting job,
            List<String> preferredCompanies, List<String> preferredLocations,
            List<String> preferredTitles, List<String> preferredSkills) {
        if (!preferredCompanies.isEmpty() && preferredCompanies.contains(job.getCompany())) return true;
        if (!preferredLocations.isEmpty() && job.getLocations() != null) {
            for (String pl : preferredLocations) if (job.getLocations().contains(pl)) return true;
        }
        if (!preferredTitles.isEmpty() && job.getTitle() != null) {
            String titleLower = job.getTitle().toLowerCase();
            for (String t : preferredTitles) if (titleLower.contains(t.toLowerCase())) return true;
        }
        if (!preferredSkills.isEmpty() && job.getSkills() != null) {
            String norm = "," + job.getSkills().toLowerCase().replace(", ", ",").replace(" ,", ",") + ",";
            for (String s : preferredSkills) if (norm.contains("," + s.toLowerCase() + ",")) return true;
        }
        return false;
    }

    // Matches against every value currently marked preferred=true across all filter tables,
    // regardless of what's selected in any particular page request.
    public boolean matchesAnyPreferred(JobPosting job, FilterStateManager.AllFilterStates all) {
        return matches(job,
                preferredKeys(all.companiesPreferred()),
                preferredKeys(all.locationsPreferred()),
                preferredKeys(all.titlesPreferred()),
                preferredKeys(all.skillsPreferred()));
    }

    private static List<String> preferredKeys(Map<String, Boolean> preferredMap) {
        return preferredMap.entrySet().stream()
                .filter(Map.Entry::getValue)
                .map(Map.Entry::getKey)
                .toList();
    }
}

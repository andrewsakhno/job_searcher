package com.jobsearcher.web;

import com.jobsearcher.manager.FilterStateManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.*;
import com.jobsearcher.repository.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/properties")
public class PropertyApiController {

    private static final Set<String> ALLOWED_FILTER_NAMES =
            Set.of("companies", "locations", "sources", "subSources", "skills", "actions", "titles", "fbGroups", "fbAuthors");
    private static final int MIN_EXCLUDED_TITLE_LENGTH = 3;

    private final FilterTitlesRepository titlesRepo;
    private final FilterSkillsRepository skillsRepo;
    private final FilterLocationsRepository locationsRepo;
    private final FilterCompaniesRepository companiesRepo;
    private final FilterSourcesRepository sourcesRepo;
    private final FilterSubSourcesRepository subSourcesRepo;
    private final FilterActionsRepository actionsRepo;
    private final FilterFbGroupsRepository fbGroupsRepo;
    private final FilterFbAuthorsRepository fbAuthorsRepo;
    private final FilterStateManager filterStateManager;
    private final JsPropertyManager jsPropertyManager;

    public PropertyApiController(FilterTitlesRepository titlesRepo,
                                 FilterSkillsRepository skillsRepo,
                                 FilterLocationsRepository locationsRepo,
                                 FilterCompaniesRepository companiesRepo,
                                 FilterSourcesRepository sourcesRepo,
                                 FilterSubSourcesRepository subSourcesRepo,
                                 FilterActionsRepository actionsRepo,
                                 FilterFbGroupsRepository fbGroupsRepo,
                                 FilterFbAuthorsRepository fbAuthorsRepo,
                                 FilterStateManager filterStateManager,
                                 JsPropertyManager jsPropertyManager) {
        this.titlesRepo = titlesRepo;
        this.skillsRepo = skillsRepo;
        this.locationsRepo = locationsRepo;
        this.companiesRepo = companiesRepo;
        this.sourcesRepo = sourcesRepo;
        this.subSourcesRepo = subSourcesRepo;
        this.actionsRepo = actionsRepo;
        this.fbGroupsRepo = fbGroupsRepo;
        this.fbAuthorsRepo = fbAuthorsRepo;
        this.filterStateManager = filterStateManager;
        this.jsPropertyManager = jsPropertyManager;
    }

    private static boolean isAllowedKvKey(String key) {
        return key.startsWith("filter_popup_") || key.equals("search_divider_width")
                || key.equals("parse_score_enabled") || key.equals("hide_applied_deleted")
                || key.equals("vector_score_min_filter") || key.equals("recommended_first");
    }

    @GetMapping("/kv/{key}")
    public Map<String, String> getKvProperty(@PathVariable String key) {
        if (!isAllowedKvKey(key)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown key: " + key);
        }
        String value = jsPropertyManager.findById(key).map(JsProperty::getValue).orElse("");
        return Map.of("value", value);
    }

    @PutMapping("/kv/{key}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setKvProperty(@PathVariable String key, @RequestBody Map<String, String> body) {
        if (!isAllowedKvKey(key)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown key: " + key);
        }
        jsPropertyManager.save(new JsProperty(key, body.getOrDefault("value", "")));
    }

    public record FilterStateDto(String value, boolean preferred) {}

    @GetMapping("/filter-state/{name}")
    public List<FilterStateDto> getFilterState(@PathVariable String name) {
        if (!ALLOWED_FILTER_NAMES.contains(name)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown filter name: " + name);
        }
        return filterStateManager.findPreferredMap(name).entrySet().stream()
                .map(e -> new FilterStateDto(e.getKey(), e.getValue()))
                .sorted(Comparator.comparing(FilterStateDto::value))
                .collect(Collectors.toList());
    }

    @DeleteMapping("/filter-states")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resetAllFilterStates() {
        titlesRepo.deleteAll();
        skillsRepo.deleteAll();
        locationsRepo.deleteAll();
        companiesRepo.deleteAll();
        sourcesRepo.deleteAll();
        subSourcesRepo.deleteAll();
        actionsRepo.deleteAll();
        fbGroupsRepo.deleteAll();
        fbAuthorsRepo.deleteAll();
    }

    @DeleteMapping("/filter-state/{name}/{value}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteFilterValue(@PathVariable String name, @PathVariable String value) {
        if (!ALLOWED_FILTER_NAMES.contains(name)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown filter name: " + name);
        }
        filterStateManager.deleteByNameAndValue(name, value);
    }

    @PostMapping("/filter-state/{name}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void saveFilterState(@PathVariable String name, @RequestBody Map<String, String> body) {
        if (!ALLOWED_FILTER_NAMES.contains(name)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown filter name: " + name);
        }
        String value = body.getOrDefault("value", "");
        boolean preferred = "true".equals(body.get("preferred"));

        switch (name) {
            case "titles" -> {
                if (value.isEmpty()) { titlesRepo.deleteAll(); return; }
                if (!preferred && value.trim().length() < MIN_EXCLUDED_TITLE_LENGTH) {
                    // Excluded titles are matched as a raw substring against every vacancy title
                    // (see VacancySpecService.resolveNonExcludedTitleIds / AhoCorasick) — a short
                    // pattern like a single letter matches nearly every title and silently hides
                    // the whole vacancy list, so refuse to save one.
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "Excluded title must be at least " + MIN_EXCLUDED_TITLE_LENGTH + " characters");
                }
                Optional<FilterTitles> ex = titlesRepo.findById(value);
                if (ex.isPresent() && ex.get().isPreferred() == preferred) return;
                FilterTitles fs = new FilterTitles(value, LocalDateTime.now());
                fs.setPreferred(preferred);
                titlesRepo.save(fs);
            }
            case "skills" -> {
                if (value.isEmpty()) { skillsRepo.deleteAll(); return; }
                Optional<FilterSkills> ex = skillsRepo.findById(value);
                if (ex.isPresent() && ex.get().isPreferred() == preferred) return;
                FilterSkills fs = new FilterSkills(value, LocalDateTime.now());
                fs.setPreferred(preferred);
                skillsRepo.save(fs);
            }
            case "locations" -> {
                if (value.isEmpty()) { locationsRepo.deleteAll(); return; }
                Optional<FilterLocations> ex = locationsRepo.findById(value);
                if (ex.isPresent() && ex.get().isPreferred() == preferred) return;
                FilterLocations fs = new FilterLocations(value, LocalDateTime.now());
                fs.setPreferred(preferred);
                locationsRepo.save(fs);
            }
            case "companies" -> {
                if (value.isEmpty()) { companiesRepo.deleteAll(); return; }
                Optional<FilterCompanies> ex = companiesRepo.findById(value);
                if (ex.isPresent() && ex.get().isPreferred() == preferred) return;
                FilterCompanies fs = new FilterCompanies(value, LocalDateTime.now());
                fs.setPreferred(preferred);
                companiesRepo.save(fs);
            }
            case "sources" -> {
                if (value.isEmpty()) { sourcesRepo.deleteAll(); return; }
                Optional<FilterSources> ex = sourcesRepo.findById(value);
                if (ex.isPresent() && ex.get().isPreferred() == preferred) return;
                FilterSources fs = new FilterSources(value, LocalDateTime.now());
                fs.setPreferred(preferred);
                sourcesRepo.save(fs);
            }
            case "subSources" -> {
                if (value.isEmpty()) { subSourcesRepo.deleteAll(); return; }
                Optional<FilterSubSources> ex = subSourcesRepo.findById(value);
                if (ex.isPresent() && ex.get().isPreferred() == preferred) return;
                FilterSubSources fs = new FilterSubSources(value, LocalDateTime.now());
                fs.setPreferred(preferred);
                subSourcesRepo.save(fs);
            }
            case "actions" -> {
                if (value.isEmpty()) { actionsRepo.deleteAll(); return; }
                Optional<FilterActions> ex = actionsRepo.findById(value);
                if (ex.isPresent() && ex.get().isPreferred() == preferred) return;
                FilterActions fs = new FilterActions(value, LocalDateTime.now());
                fs.setPreferred(preferred);
                actionsRepo.save(fs);
            }
            case "fbGroups" -> {
                if (value.isEmpty()) { fbGroupsRepo.deleteAll(); return; }
                Optional<FilterFbGroups> ex = fbGroupsRepo.findById(value);
                if (ex.isPresent() && ex.get().isPreferred() == preferred) return;
                FilterFbGroups fs = new FilterFbGroups(value, LocalDateTime.now());
                fs.setPreferred(preferred);
                fbGroupsRepo.save(fs);
            }
            case "fbAuthors" -> {
                if (value.isEmpty()) { fbAuthorsRepo.deleteAll(); return; }
                Optional<FilterFbAuthors> ex = fbAuthorsRepo.findById(value);
                if (ex.isPresent() && ex.get().isPreferred() == preferred) return;
                FilterFbAuthors fs = new FilterFbAuthors(value, LocalDateTime.now());
                fs.setPreferred(preferred);
                fbAuthorsRepo.save(fs);
            }
        }
    }
}

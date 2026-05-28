package com.jobsearcher.web;

import com.jobsearcher.manager.FilterStateManager;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.FilterState;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.service.VacancySpecService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

@Controller
public class VacanciesController {

    private static final Logger log = LoggerFactory.getLogger(VacanciesController.class);

    private static final String PROP_ACTIVE_FILTER = "active_vacancies_filter";

    private final JobPostingManager jobPostingManager;
    private final JsPropertyManager jsPropertyManager;
    private final VacancySpecService specService;
    private final FilterStateManager filterStateManager;

    public VacanciesController(JobPostingManager jobPostingManager,
                               JsPropertyManager jsPropertyManager,
                               VacancySpecService specService,
                               FilterStateManager filterStateManager) {
        this.jobPostingManager = jobPostingManager;
        this.jsPropertyManager = jsPropertyManager;
        this.specService = specService;
        this.filterStateManager = filterStateManager;
    }

    private List<String> resolveFilter(List<String> urlParam, String dbKey) {
        if (urlParam != null) return urlParam;
        return filterStateManager.findById(dbKey)
            .map(FilterState::getValue)
            .filter(v -> !v.isBlank())
            .<List<String>>map(v -> Arrays.asList(v.split(",")))
            .orElse(List.of());
    }

    @GetMapping("/")
    public String index() {
        return "redirect:/vacancies";
    }

    @GetMapping("/vacancies")
    public String vacancies(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(required = false) String keyword,
            @RequestParam(name = "locations", required = false) List<String> locations,
            @RequestParam(name = "companies", required = false) List<String> companies,
            @RequestParam(name = "titles",    required = false) List<String> titles,
            @RequestParam(name = "skills",    required = false) List<String> skills,
            @RequestParam(name = "sources",   required = false) List<String> sources,
            @RequestParam(name = "actions",   required = false) List<String> actions,
            Model model
    ) {
        if (keyword != null) {
            jsPropertyManager.save(new JsProperty(PROP_ACTIVE_FILTER, keyword));
        } else {
            keyword = jsPropertyManager.findById(PROP_ACTIVE_FILTER).map(JsProperty::getValue).orElse("");
        }

        List<String> selectedLocations     = resolveFilter(locations, "locations");
        List<String> selectedCompanies     = resolveFilter(companies, "companies");
        List<String> selectedTitleFilters  = resolveFilter(titles,    "titles");
        List<String> selectedSkills        = resolveFilter(skills,    "skills");
        List<String> selectedSources       = resolveFilter(sources,   "sources");
        // actions: absent URL param → try DB; DB absent or empty → null (server default: both checked)
        List<String> effectiveActions = actions != null ? actions :
            filterStateManager.findById("actions")
                .map(FilterState::getValue)
                .filter(v -> !v.isBlank())
                .<List<String>>map(v -> Arrays.asList(v.split(",")))
                .orElse(null);
        List<String> selectedActions   = VacancySpecService.resolveActions(effectiveActions);
        // Hidden inputs / pagination links preserve the raw `actions` URL param only when
        // it differs from the default (both apply+delete selected, i.e. no param). This keeps
        // bookmarkable URLs short for the common case.
        List<String> actionsUrlParam = effectiveActions != null ? effectiveActions : List.of();

        // For each filter: preferred items (added via Include in modal) are excluded from the
        // WHERE clause and instead boost matching vacancies to the top of results via ORDER BY.
        // DB keys store values as-is from URL params (e.g. "-Java" for excluded skills/titles).
        Map<String, Boolean> skillsPreferredMap    = filterStateManager.findPreferredMap("skills");
        Map<String, Boolean> titlesPreferredMap    = filterStateManager.findPreferredMap("titles");
        Map<String, Boolean> companiesPreferredMap = filterStateManager.findPreferredMap("companies");
        Map<String, Boolean> locationsPreferredMap = filterStateManager.findPreferredMap("locations");

        List<String> preferredSkillNames    = new ArrayList<>();
        List<String> preferredTitleNames    = new ArrayList<>();
        List<String> preferredCompanyNames  = new ArrayList<>();
        List<String> preferredLocationNames = new ArrayList<>();
        List<String> regularSkills    = new ArrayList<>();
        List<String> regularTitles    = new ArrayList<>();
        List<String> regularCompanies = new ArrayList<>();
        List<String> regularLocations = new ArrayList<>();

        for (String skill : selectedSkills) {
            if (skill.startsWith("-") && skillsPreferredMap.getOrDefault(skill, false)) {
                preferredSkillNames.add(skill.substring(1).trim());
            } else {
                regularSkills.add(skill);
            }
        }
        for (String title : selectedTitleFilters) {
            if (title.startsWith("-") && titlesPreferredMap.getOrDefault(title, false)) {
                preferredTitleNames.add(title.substring(1).trim());
            } else {
                regularTitles.add(title);
            }
        }
        for (String company : selectedCompanies) {
            if (companiesPreferredMap.getOrDefault(company, false)) {
                preferredCompanyNames.add(company);
            } else {
                regularCompanies.add(company);
            }
        }
        for (String location : selectedLocations) {
            if (locationsPreferredMap.getOrDefault(location, false)) {
                preferredLocationNames.add(location);
            } else {
                regularLocations.add(location);
            }
        }

        boolean hasBoost = !preferredSkillNames.isEmpty() || !preferredTitleNames.isEmpty()
                || !preferredCompanyNames.isEmpty() || !preferredLocationNames.isEmpty();
        Sort sort = hasBoost ? Sort.unsorted() : Sort.by("discoveredAt").descending();
        Pageable pageable = PageRequest.of(page, 20, sort);
        var spec = specService.build(keyword, regularLocations, regularCompanies, regularTitles, regularSkills, selectedSources, selectedActions)
                              .and(specService.buildPreferredBoost(preferredSkillNames, preferredTitleNames, preferredCompanyNames, preferredLocationNames));
        var jobPage = jobPostingManager.findAll(spec, pageable);

        // Facet options: derived from the base (keyword) filter only — so toggling a
        // location does not collapse the company/skills option lists, and vice versa.
        var baseSpec = specService.build(keyword);
        List<JobPosting> baseMatches = jobPostingManager.findAll(baseSpec);

        log.debug("[vacancies] repo: page={}/{} base={}", jobPage.getNumberOfElements(), jobPage.getTotalElements(), baseMatches.size());
        log.debug("[vacancies] отобрано {}/{} (стр.{}, keyword='{}')",
                jobPage.getTotalElements(), baseMatches.size(), page, keyword);

        List<String> allLocations = baseMatches.stream()
                .map(JobPosting::getLocation)
                .filter(s -> s != null && !s.isBlank())
                .distinct()
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .toList();

        List<String> allCompanies = baseMatches.stream()
                .map(JobPosting::getCompany)
                .filter(s -> s != null && !s.isBlank())
                .distinct()
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .toList();

        List<String> allSources = baseMatches.stream()
                .map(JobPosting::getSource)
                .filter(s -> s != null && !s.isBlank())
                .distinct()
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .toList();

        Set<String> skillSet = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (JobPosting j : baseMatches) {
            String s = j.getSkills();
            if (s == null || s.isBlank()) continue;
            Arrays.stream(s.split(","))
                    .map(String::trim)
                    .filter(t -> !t.isBlank())
                    .forEach(skillSet::add);
        }
        List<String> allSkills = new ArrayList<>(skillSet);

        model.addAttribute("jobs", jobPage);
        model.addAttribute("keyword", keyword);
        model.addAttribute("currentPage", page);
        model.addAttribute("totalPages", jobPage.getTotalPages());
        model.addAttribute("allLocations", allLocations);
        model.addAttribute("allCompanies", allCompanies);
        model.addAttribute("allSkills", allSkills);
        model.addAttribute("allSources", allSources);
        model.addAttribute("selectedLocations", selectedLocations);
        model.addAttribute("selectedCompanies", selectedCompanies);
        model.addAttribute("selectedTitleFilters", selectedTitleFilters);
        model.addAttribute("selectedSkills", selectedSkills);
        model.addAttribute("selectedSources", selectedSources);
        model.addAttribute("selectedActions", selectedActions);
        model.addAttribute("preferredSkillNames", preferredSkillNames);
        model.addAttribute("preferredTitleNames", preferredTitleNames);
        model.addAttribute("preferredCompanyNames", preferredCompanyNames);
        model.addAttribute("preferredLocationNames", preferredLocationNames);
        model.addAttribute("actionsUrlParam", actionsUrlParam);

        return "vacancies";
    }

    @GetMapping("/vacancy")
    public String singleVacancy(@RequestParam String id, Model model) {
        var job = jobPostingManager.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        model.addAttribute("job", job);
        return "vacancy";
    }

    @GetMapping("/api/vacancies/page")
    public ResponseEntity<?> vacanciesJson(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(required = false) String keyword,
            @RequestParam(name = "locations", required = false) List<String> locations,
            @RequestParam(name = "companies", required = false) List<String> companies,
            @RequestParam(name = "titles",    required = false) List<String> titles,
            @RequestParam(name = "skills",    required = false) List<String> skills,
            @RequestParam(name = "sources",   required = false) List<String> sources,
            @RequestParam(name = "actions",   required = false) List<String> actions,
            @RequestParam(defaultValue = "false") boolean noFilters
    ) {
        if (keyword != null) {
            jsPropertyManager.save(new JsProperty(PROP_ACTIVE_FILTER, keyword));
        } else {
            keyword = jsPropertyManager.findById(PROP_ACTIVE_FILTER).map(JsProperty::getValue).orElse("");
        }

        Pageable pageable = PageRequest.of(page, 20, Sort.by("discoveredAt").descending());
        var spec = noFilters
                ? specService.build(keyword)
                : specService.build(keyword,
                        resolveFilter(locations, "locations"),
                        resolveFilter(companies, "companies"),
                        resolveFilter(titles,    "titles"),
                        resolveFilter(skills,    "skills"),
                        resolveFilter(sources,   "sources"),
                        VacancySpecService.resolveActions(
                                actions != null ? actions :
                                filterStateManager.findById("actions")
                                        .map(FilterState::getValue)
                                        .filter(v -> !v.isBlank())
                                        .<List<String>>map(v -> Arrays.asList(v.split(",")))
                                        .orElse(null)));
        var jobPage = jobPostingManager.findAll(spec, pageable);

        List<JobPosting> baseMatches = noFilters
                ? jobPage.getContent()
                : jobPostingManager.findAll(specService.build(keyword));

        List<String> allLocations = baseMatches.stream()
                .map(JobPosting::getLocation)
                .filter(s -> s != null && !s.isBlank())
                .distinct()
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .toList();

        List<String> allCompanies = baseMatches.stream()
                .map(JobPosting::getCompany)
                .filter(s -> s != null && !s.isBlank())
                .distinct()
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .toList();

        List<String> allSources = baseMatches.stream()
                .map(JobPosting::getSource)
                .filter(s -> s != null && !s.isBlank())
                .distinct()
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .toList();

        Set<String> skillSet = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (JobPosting j : baseMatches) {
            String s = j.getSkills();
            if (s == null || s.isBlank()) continue;
            Arrays.stream(s.split(","))
                    .map(String::trim)
                    .filter(t -> !t.isBlank())
                    .forEach(skillSet::add);
        }
        List<String> allSkills = new ArrayList<>(skillSet);

        return ResponseEntity.ok(new VacanciesPageResponse(
            PageData.of(jobPage),
            new FacetOptions(allLocations, allCompanies, allSkills, allSources)
        ));
    }

    public record PageData<T>(List<T> content, int number, int size, long totalElements, int totalPages) {
        public static <T> PageData<T> of(Page<T> page) {
            return new PageData<>(page.getContent(), page.getNumber(), page.getSize(),
                    page.getTotalElements(), page.getTotalPages());
        }
    }
    public record FacetOptions(List<String> locations, List<String> companies, List<String> skills, List<String> sources) {}
    public record VacanciesPageResponse(PageData<JobPosting> jobs, FacetOptions facets) {}
}

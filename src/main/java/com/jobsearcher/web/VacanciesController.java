package com.jobsearcher.web;

import com.jobsearcher.config.VacanciesColumnsConfig;
import com.jobsearcher.manager.FilterStateManager;
import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.service.VacancySpecService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

@Controller
public class VacanciesController {

    private static final Logger log = LoggerFactory.getLogger(VacanciesController.class);

    private static final String PROP_ACTIVE_FILTER = "active_vacancies_filter";

    private final JobPostingManager jobPostingManager;
    private final JsPropertyManager jsPropertyManager;
    private final VacancySpecService specService;
    private final FilterStateManager filterStateManager;
    private final VacanciesColumnsConfig columnsConfig;

    public VacanciesController(JobPostingManager jobPostingManager,
                               JsPropertyManager jsPropertyManager,
                               VacancySpecService specService,
                               FilterStateManager filterStateManager,
                               VacanciesColumnsConfig columnsConfig) {
        this.jobPostingManager = jobPostingManager;
        this.jsPropertyManager = jsPropertyManager;
        this.specService = specService;
        this.filterStateManager = filterStateManager;
        this.columnsConfig = columnsConfig;
    }

    private List<String> resolveFilter(List<String> urlParam, String dbKey) {
        if (urlParam != null) return urlParam;
        return filterStateManager.findValues(dbKey);
    }

    private boolean isPreferredMatch(JobPosting job,
            List<String> preferredCompanies, List<String> preferredLocations,
            List<String> preferredTitles, List<String> preferredSkills) {
        if (!preferredCompanies.isEmpty() && preferredCompanies.contains(job.getCompany())) return true;
        if (!preferredLocations.isEmpty() && job.getLocation() != null) {
            List<String> tokens = Arrays.asList(job.getLocation().split(", "));
            for (String pl : preferredLocations) if (tokens.contains(pl)) return true;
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

    private Set<String> computePreferredHighlightJobIds(List<JobPosting> jobs,
            List<String> preferredCompanies, List<String> preferredLocations,
            List<String> preferredTitles, List<String> preferredSkills) {
        if (preferredCompanies.isEmpty() && preferredLocations.isEmpty()
                && preferredTitles.isEmpty() && preferredSkills.isEmpty()) return Set.of();
        LocalDate today = LocalDate.now();
        return jobs.stream()
            .filter(job -> {
                if (job.getDiscoveredAt() == null) return false;
                long ageDays = ChronoUnit.DAYS.between(job.getDiscoveredAt().toLocalDate(), today);
                return ageDays <= 3 && isPreferredMatch(job, preferredCompanies, preferredLocations, preferredTitles, preferredSkills);
            })
            .map(JobPosting::getJobId)
            .collect(Collectors.toSet());
    }

    private Set<String> computePreferredTitleMatchJobIds(List<JobPosting> jobs, List<String> preferredTitles) {
        if (preferredTitles.isEmpty()) return Set.of();
        return jobs.stream()
            .filter(job -> {
                if (job.getTitle() == null) return false;
                String titleLower = job.getTitle().toLowerCase();
                for (String t : preferredTitles) if (titleLower.contains(t.toLowerCase())) return true;
                return false;
            })
            .map(JobPosting::getJobId)
            .collect(Collectors.toSet());
    }

    private record ResolvedSpec(
        Specification<JobPosting> spec,
        Sort sort,
        List<String> preferredSkillNames,
        List<String> preferredTitleNames,
        List<String> preferredCompanyNames,
        List<String> preferredLocationNames,
        List<String> excludedLocationNames
    ) {}

    private ResolvedSpec buildSpecWithPreferred(
            String keyword,
            List<String> selectedLocations,
            List<String> selectedCompanies,
            List<String> selectedTitleFilters,
            List<String> selectedSkills,
            List<String> selectedSources,
            List<String> selectedActions) {

        Map<String, Boolean> skillsPreferredMap    = filterStateManager.findPreferredMap("skills").entrySet().stream()
                .collect(Collectors.toMap(e -> e.getKey().toLowerCase(), Map.Entry::getValue, (a, b) -> a || b));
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
            String lower = skill.toLowerCase();
            if (skillsPreferredMap.getOrDefault(lower, false)) {
                preferredSkillNames.add(lower);
            } else {
                regularSkills.add("-" + lower);
            }
        }
        for (String title : selectedTitleFilters) {
            if (titlesPreferredMap.getOrDefault(title, false)) {
                preferredTitleNames.add(title);
            } else {
                regularTitles.add("-" + title);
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
        Specification<JobPosting> spec =
                specService.build(keyword, regularLocations, regularCompanies, regularTitles,
                                  regularSkills, selectedSources, selectedActions)
                           .and(specService.buildPreferredBoost(preferredSkillNames, preferredTitleNames,
                                                                preferredCompanyNames, preferredLocationNames));
        return new ResolvedSpec(spec, sort, preferredSkillNames, preferredTitleNames,
                                preferredCompanyNames, preferredLocationNames, regularLocations);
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

        List<String> selectedLocations    = resolveFilter(locations, "locations");
        List<String> selectedCompanies    = resolveFilter(companies, "companies");
        List<String> selectedTitleFilters = resolveFilter(titles,    "titles");
        List<String> selectedSkills       = resolveFilter(skills,    "skills");
        List<String> selectedSources      = resolveFilter(sources,   "sources");

        List<String> dbActions = filterStateManager.findValues("actions");
        List<String> effectiveActions = actions != null ? actions : (dbActions.isEmpty() ? null : dbActions);
        List<String> selectedActions  = VacancySpecService.resolveActions(effectiveActions);
        List<String> actionsUrlParam  = effectiveActions != null ? effectiveActions : List.of();

        ResolvedSpec rs = buildSpecWithPreferred(keyword, selectedLocations, selectedCompanies,
                selectedTitleFilters, selectedSkills, selectedSources, selectedActions);

        Pageable pageable = PageRequest.of(page, 20, rs.sort());
        var jobPage = jobPostingManager.findAll(rs.spec(), pageable);

        var baseSpec    = specService.build(keyword);
        List<JobPosting> baseMatches = jobPostingManager.findAll(baseSpec);

        log.debug("[vacancies] repo: page={}/{} base={}", jobPage.getNumberOfElements(), jobPage.getTotalElements(), baseMatches.size());

        List<String> allLocations = baseMatches.stream()
                .map(JobPosting::getLocation).filter(s -> s != null && !s.isBlank())
                .flatMap(loc -> Arrays.stream(loc.split(", ")))
                .map(String::trim).filter(s -> !s.isBlank())
                .distinct().sorted(String.CASE_INSENSITIVE_ORDER).toList();
        List<String> allCompanies = baseMatches.stream()
                .map(JobPosting::getCompany).filter(s -> s != null && !s.isBlank())
                .distinct().sorted(String.CASE_INSENSITIVE_ORDER).toList();
        List<String> allSources = baseMatches.stream()
                .map(JobPosting::getSource).filter(s -> s != null && !s.isBlank())
                .distinct().sorted(String.CASE_INSENSITIVE_ORDER).toList();

        Set<String> skillSet = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (JobPosting j : baseMatches) {
            String s = j.getSkills();
            if (s == null || s.isBlank()) continue;
            Arrays.stream(s.split(",")).map(String::trim).filter(t -> !t.isBlank()).forEach(skillSet::add);
        }

        model.addAttribute("jobs", jobPage);
        model.addAttribute("keyword", keyword);
        model.addAttribute("currentPage", page);
        model.addAttribute("totalPages", jobPage.getTotalPages());
        model.addAttribute("allLocations", allLocations);
        model.addAttribute("allCompanies", allCompanies);
        model.addAttribute("allSkills", new ArrayList<>(skillSet));
        model.addAttribute("allSources", allSources);
        model.addAttribute("selectedLocations", selectedLocations);
        model.addAttribute("selectedCompanies", selectedCompanies);
        model.addAttribute("selectedTitleFilters", selectedTitleFilters);
        model.addAttribute("selectedSkills", selectedSkills);
        model.addAttribute("selectedSources", selectedSources);
        model.addAttribute("selectedActions", selectedActions);
        model.addAttribute("preferredSkillNames",    rs.preferredSkillNames());
        model.addAttribute("preferredTitleNames",    rs.preferredTitleNames());
        model.addAttribute("preferredCompanyNames",  rs.preferredCompanyNames());
        model.addAttribute("preferredLocationNames", rs.preferredLocationNames());
        model.addAttribute("excludedLocationNames",  rs.excludedLocationNames());
        model.addAttribute("actionsUrlParam", actionsUrlParam);
        model.addAttribute("preferredHighlightJobIds", computePreferredHighlightJobIds(
            jobPage.getContent(),
            rs.preferredCompanyNames(), rs.preferredLocationNames(),
            rs.preferredTitleNames(), rs.preferredSkillNames()));
        model.addAttribute("preferredTitleMatchJobIds", computePreferredTitleMatchJobIds(
            jobPage.getContent(), rs.preferredTitleNames()));

        Map<String, Boolean> columnVisibility = new java.util.HashMap<>();
        for (var col : columnsConfig.getColumns()) {
            columnVisibility.put(col.getTitle(), col.isVisible());
        }
        model.addAttribute("columnVisibility", columnVisibility);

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

        Page<JobPosting> jobPage;
        ResolvedSpec rs = null;
        if (noFilters) {
            Pageable pageable = PageRequest.of(page, 20, Sort.by("discoveredAt").descending());
            jobPage = jobPostingManager.findAll(specService.build(keyword), pageable);
        } else {
            List<String> selectedLocations    = resolveFilter(locations, "locations");
            List<String> selectedCompanies    = resolveFilter(companies, "companies");
            List<String> selectedTitleFilters = resolveFilter(titles,    "titles");
            List<String> selectedSkills       = resolveFilter(skills,    "skills");
            List<String> selectedSources      = resolveFilter(sources,   "sources");
            List<String> dbActions2 = filterStateManager.findValues("actions");
            List<String> effectiveActions = actions != null ? actions : (dbActions2.isEmpty() ? null : dbActions2);
            List<String> selectedActions = VacancySpecService.resolveActions(effectiveActions);

            rs = buildSpecWithPreferred(keyword, selectedLocations, selectedCompanies,
                    selectedTitleFilters, selectedSkills, selectedSources, selectedActions);
            Pageable pageable = PageRequest.of(page, 20, rs.sort());
            jobPage = jobPostingManager.findAll(rs.spec(), pageable);
        }

        List<JobPosting> baseMatches = noFilters
                ? jobPage.getContent()
                : jobPostingManager.findAll(specService.build(keyword));

        List<String> allLocations = baseMatches.stream()
                .map(JobPosting::getLocation).filter(s -> s != null && !s.isBlank())
                .flatMap(loc -> Arrays.stream(loc.split(", ")))
                .map(String::trim).filter(s -> !s.isBlank())
                .distinct().sorted(String.CASE_INSENSITIVE_ORDER).toList();
        List<String> allCompanies = baseMatches.stream()
                .map(JobPosting::getCompany).filter(s -> s != null && !s.isBlank())
                .distinct().sorted(String.CASE_INSENSITIVE_ORDER).toList();
        List<String> allSources = baseMatches.stream()
                .map(JobPosting::getSource).filter(s -> s != null && !s.isBlank())
                .distinct().sorted(String.CASE_INSENSITIVE_ORDER).toList();

        Set<String> skillSet = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (JobPosting j : baseMatches) {
            String s = j.getSkills();
            if (s == null || s.isBlank()) continue;
            Arrays.stream(s.split(",")).map(String::trim).filter(t -> !t.isBlank()).forEach(skillSet::add);
        }

        Set<String> preferredHighlightJobIds = (rs != null)
            ? computePreferredHighlightJobIds(jobPage.getContent(),
                rs.preferredCompanyNames(), rs.preferredLocationNames(),
                rs.preferredTitleNames(), rs.preferredSkillNames())
            : Set.of();
        Set<String> preferredTitleJobIds = (rs != null)
            ? computePreferredTitleMatchJobIds(jobPage.getContent(), rs.preferredTitleNames())
            : Set.of();

        Map<String, Boolean> columnVisibility = new java.util.HashMap<>();
        for (var col : columnsConfig.getColumns()) {
            columnVisibility.put(col.getTitle(), col.isVisible());
        }

        return ResponseEntity.ok(new VacanciesPageResponse(
            PageData.of(jobPage),
            new FacetOptions(allLocations, allCompanies, new ArrayList<>(skillSet), allSources),
            preferredHighlightJobIds,
            preferredTitleJobIds,
            rs != null ? rs.preferredCompanyNames()   : List.of(),
            rs != null ? rs.preferredLocationNames()  : List.of(),
            rs != null ? rs.preferredSkillNames()     : List.of(),
            rs != null ? rs.excludedLocationNames()   : List.of(),
            columnVisibility
        ));
    }

    public record PageData<T>(List<T> content, int number, int size, long totalElements, int totalPages) {
        public static <T> PageData<T> of(Page<T> page) {
            return new PageData<>(page.getContent(), page.getNumber(), page.getSize(),
                    page.getTotalElements(), page.getTotalPages());
        }
    }
    public record FacetOptions(List<String> locations, List<String> companies, List<String> skills, List<String> sources) {}
    public record VacanciesPageResponse(
        PageData<JobPosting> jobs,
        FacetOptions facets,
        Set<String> preferredHighlightJobIds,
        Set<String> preferredTitleJobIds,
        List<String> preferredCompanyNames,
        List<String> preferredLocationNames,
        List<String> preferredSkillNames,
        List<String> excludedLocationNames,
        Map<String, Boolean> columnVisibility
    ) {}
}

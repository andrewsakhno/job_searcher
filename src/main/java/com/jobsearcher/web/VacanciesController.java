package com.jobsearcher.web;

import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.repository.JobPostingRepository;
import com.jobsearcher.repository.JsPropertyRepository;
import com.jobsearcher.service.FilterConfigService;
import com.jobsearcher.service.VacancySpecService;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

@Controller
public class VacanciesController {

    private static final String PROP_ACTIVE_FILTER = "active_vacancies_filter";

    private final JobPostingRepository repository;
    private final JsPropertyRepository propertiesRepository;
    private final FilterConfigService filterConfigService;
    private final VacancySpecService specService;

    public VacanciesController(JobPostingRepository repository,
                               JsPropertyRepository propertiesRepository,
                               FilterConfigService filterConfigService,
                               VacancySpecService specService) {
        this.repository = repository;
        this.propertiesRepository = propertiesRepository;
        this.filterConfigService = filterConfigService;
        this.specService = specService;
    }

    @GetMapping("/")
    public String index() {
        return "redirect:/vacancies";
    }

    @GetMapping("/vacancies")
    public String vacancies(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "false") boolean smartFilter,
            @RequestParam(name = "locations", required = false) List<String> locations,
            @RequestParam(name = "companies", required = false) List<String> companies,
            @RequestParam(name = "skills",    required = false) List<String> skills,
            @RequestParam(name = "sources",   required = false) List<String> sources,
            Model model
    ) {
        if (keyword != null) {
            if (!smartFilter) {
                propertiesRepository.save(new JsProperty(PROP_ACTIVE_FILTER, keyword));
            }
        } else {
            keyword = smartFilter
                    ? filterConfigService.getEffectiveFilter()
                    : propertiesRepository.findById(PROP_ACTIVE_FILTER).map(JsProperty::getValue).orElse("");
        }

        List<String> selectedLocations = locations == null ? List.of() : locations;
        List<String> selectedCompanies = companies == null ? List.of() : companies;
        List<String> selectedSkills    = skills    == null ? List.of() : skills;
        List<String> selectedSources   = sources   == null ? List.of() : sources;

        boolean filterInDb = filterConfigService.isFilterInDb();
        String filterValue = filterConfigService.getEffectiveFilter();

        Pageable pageable = PageRequest.of(page, 20, Sort.by("discoveredAt").descending());
        var spec = specService.build(keyword, smartFilter, selectedLocations, selectedCompanies, selectedSkills, selectedSources);
        var jobPage = repository.findAll(spec, pageable);

        // Facet options: derived from the base (keyword + smart) filter only — so toggling a
        // location does not collapse the company/skills option lists, and vice versa.
        var baseSpec = specService.build(keyword, smartFilter);
        List<JobPosting> baseMatches = repository.findAll(baseSpec);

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
        model.addAttribute("filterValue", filterValue);
        model.addAttribute("filterInDb", filterInDb);
        model.addAttribute("smartFilter", smartFilter);
        model.addAttribute("allLocations", allLocations);
        model.addAttribute("allCompanies", allCompanies);
        model.addAttribute("allSkills", allSkills);
        model.addAttribute("allSources", allSources);
        model.addAttribute("selectedLocations", selectedLocations);
        model.addAttribute("selectedCompanies", selectedCompanies);
        model.addAttribute("selectedSkills", selectedSkills);
        model.addAttribute("selectedSources", selectedSources);

        return "vacancies";
    }

    @GetMapping("/vacancy")
    public String singleVacancy(@RequestParam String id, Model model) {
        var job = repository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        model.addAttribute("job", job);
        return "vacancy";
    }
}

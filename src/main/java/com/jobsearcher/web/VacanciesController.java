package com.jobsearcher.web;

import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.repository.JobPostingRepository;
import com.jobsearcher.repository.JsPropertyRepository;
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

@Controller
public class VacanciesController {

    private static final String PROP_ACTIVE_FILTER = "active_vacancies_filter";

    private final JobPostingRepository repository;
    private final JsPropertyRepository propertiesRepository;
    private final JobSearcherProperties properties;
    private final VacancySpecService specService;

    public VacanciesController(JobPostingRepository repository,
                               JsPropertyRepository propertiesRepository,
                               JobSearcherProperties properties,
                               VacancySpecService specService) {
        this.repository = repository;
        this.propertiesRepository = propertiesRepository;
        this.properties = properties;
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
            Model model
    ) {
        if (keyword != null) {
            propertiesRepository.save(new JsProperty(PROP_ACTIVE_FILTER, keyword));
        } else {
            keyword = propertiesRepository.findById(PROP_ACTIVE_FILTER)
                    .map(JsProperty::getValue)
                    .orElse("");
        }

        Pageable pageable = PageRequest.of(page, 20, Sort.by("discoveredAt").descending());
        var jobPage = repository.findAll(specService.build(keyword, smartFilter), pageable);

        model.addAttribute("jobs", jobPage);
        model.addAttribute("keyword", keyword);
        model.addAttribute("currentPage", page);
        model.addAttribute("totalPages", jobPage.getTotalPages());
        model.addAttribute("filterConfig", properties.getSearch().getFilter());
        model.addAttribute("smartFilter", smartFilter);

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

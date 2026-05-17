package com.jobsearcher.web;

import com.jobsearcher.repository.JobPostingRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
public class VacanciesController {

    private final JobPostingRepository repository;

    public VacanciesController(JobPostingRepository repository) {
        this.repository = repository;
    }

    @GetMapping("/")
    public String index() {
        return "redirect:/vacancies";
    }

    @GetMapping("/vacancies")
    public String vacancies(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "") String keyword,
            Model model
    ) {
        Pageable pageable = PageRequest.of(page, 20, Sort.by("discoveredAt").descending());

        var jobPage = keyword.isBlank()
                ? repository.findAll(pageable)
                : repository.findByTitleContainingIgnoreCase(keyword, pageable);

        model.addAttribute("jobs", jobPage);
        model.addAttribute("keyword", keyword);
        model.addAttribute("currentPage", page);
        model.addAttribute("totalPages", jobPage.getTotalPages());

        return "vacancies";
    }
}

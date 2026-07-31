package com.jobsearcher.web;

import com.jobsearcher.service.CandidateProjectService;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseBody;

import java.util.List;
import java.util.Map;

/**
 * Backs the "Project" dropdown on the Knowledge Bank UI — the parsed-from-master-CV project catalog
 * (see {@link CandidateProjectService}). Every call re-extracts the {@code <project name="...">}
 * labels from the master CV (cheap regex, no-op if unchanged) and returns the current catalog.
 */
@Controller
public class CandidateProjectController {

    private final CandidateProjectService candidateProjectService;

    public CandidateProjectController(CandidateProjectService candidateProjectService) {
        this.candidateProjectService = candidateProjectService;
    }

    @GetMapping("/api/candidate-projects")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> list() {
        candidateProjectService.ensureParsed();
        List<Map<String, Object>> projects = candidateProjectService.listProjectsWithIds();
        return ResponseEntity.ok(Map.of("projects", projects));
    }
}

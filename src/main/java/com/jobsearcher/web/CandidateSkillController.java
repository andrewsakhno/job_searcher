package com.jobsearcher.web;

import com.jobsearcher.manager.CandidateSkillManager;
import com.jobsearcher.model.CandidateSkill;
import com.jobsearcher.service.RateLimiterService;
import com.jobsearcher.service.SkillExtractionService;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The {@code /profile} "Skills" tab table — the candidate's own skill list, superseding the old flat
 * {@code candidate_skills} CSV. See {@link SkillExtractionService} for the LLM-driven "Import from
 * Master CV" action this controller enqueues/polls.
 */
@Controller
public class CandidateSkillController {

    private final CandidateSkillManager candidateSkillManager;
    private final SkillExtractionService skillExtractionService;
    private final RateLimiterService rateLimiterService;

    public CandidateSkillController(CandidateSkillManager candidateSkillManager, SkillExtractionService skillExtractionService,
                                     RateLimiterService rateLimiterService) {
        this.candidateSkillManager = candidateSkillManager;
        this.skillExtractionService = skillExtractionService;
        this.rateLimiterService = rateLimiterService;
    }

    @GetMapping("/api/candidate-skills/page")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> page(@RequestParam(defaultValue = "0") int page) {
        Page<CandidateSkill> result = candidateSkillManager.findPage(page);
        List<Map<String, Object>> content = result.getContent().stream().map(this::meta).toList();
        return ResponseEntity.ok(Map.of(
                "content", content,
                "totalPages", result.getTotalPages(),
                "totalElements", result.getTotalElements()
        ));
    }

    /** Enqueues an "Import from Master CV" LLM extraction run — poll via {@link #pollExtract}. */
    @PostMapping("/api/candidate-skills/extract")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> extract() {
        String id = skillExtractionService.enqueueExtract();
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("id", id));
    }

    @GetMapping("/api/candidate-skills/extract/poll/{id}")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> pollExtract(@PathVariable String id) {
        return rateLimiterService.pollResult(id)
                .map(r -> {
                    Map<String, Object> body = new HashMap<>();
                    body.put("status", r.status());
                    if ("DONE".equals(r.status())) {
                        body.putAll(r.result());
                    } else if ("FAILED".equals(r.status())) {
                        body.put("error", r.error());
                    }
                    return ResponseEntity.ok(body);
                })
                .orElse(ResponseEntity.ok(Map.of("status", "PENDING")));
    }

    /** Wipes the whole table — the "Clear table" button. */
    @DeleteMapping("/api/candidate-skills")
    @ResponseBody
    public ResponseEntity<Void> clear() {
        candidateSkillManager.deleteAll();
        return ResponseEntity.noContent().build();
    }

    private Map<String, Object> meta(CandidateSkill s) {
        Map<String, Object> m = new HashMap<>();
        m.put("id", s.getId());
        m.put("skill", s.getSkill());
        m.put("createdAt", s.getCreatedAt() == null ? null : s.getCreatedAt().toString());
        return m;
    }
}

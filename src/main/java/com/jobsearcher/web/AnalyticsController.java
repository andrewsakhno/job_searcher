package com.jobsearcher.web;

import com.jobsearcher.manager.JobPostingManager;
import com.jobsearcher.service.SkillGapService;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Controller
public class AnalyticsController {

    private final JobPostingManager jobPostingManager;
    private final SkillGapService skillGapService;

    public AnalyticsController(JobPostingManager jobPostingManager, SkillGapService skillGapService) {
        this.jobPostingManager = jobPostingManager;
        this.skillGapService = skillGapService;
    }

    @GetMapping("/analytics")
    public String analyticsPage() {
        return "analytics";
    }

    @GetMapping("/api/analytics/skills")
    public ResponseEntity<?> getSkillStats(@RequestParam(defaultValue = "1") int days) {
        LocalDateTime since = LocalDateTime.now().minusDays(days);
        List<String> tokens = jobPostingManager.findSkillTokensDiscoveredSince(since);
        List<SkillGapService.SkillCount> skills = skillGapService.frequency(tokens);
        return ResponseEntity.ok(Map.of("skills", skills, "days", days));
    }
}

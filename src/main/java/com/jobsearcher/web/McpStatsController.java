package com.jobsearcher.web;

import com.jobsearcher.mcp.McpToolUsageTracker;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseBody;

import java.util.List;

@Controller
public class McpStatsController {

    private final McpToolUsageTracker tracker;

    public McpStatsController(McpToolUsageTracker tracker) {
        this.tracker = tracker;
    }

    @GetMapping("/mcp-stats")
    public String page() {
        return "mcp-stats";
    }

    @GetMapping("/api/mcp-stats")
    @ResponseBody
    public List<McpToolUsageTracker.ToolUsage> stats() {
        return tracker.usage();
    }
}

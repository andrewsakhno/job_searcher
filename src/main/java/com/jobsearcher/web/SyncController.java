package com.jobsearcher.web;

import com.jobsearcher.service.SyncService;
import com.jobsearcher.web.sync.SyncRequest;
import com.jobsearcher.web.sync.SyncResponse;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/sync")
public class SyncController {

    private final SyncService syncService;

    public SyncController(SyncService syncService) {
        this.syncService = syncService;
    }

    @GetMapping("/ping")
    public Map<String, String> ping() {
        return Map.of("service", "job-searcher");
    }

    @PostMapping
    public SyncResponse sync(@RequestBody SyncRequest request) {
        return syncService.sync(request);
    }
}

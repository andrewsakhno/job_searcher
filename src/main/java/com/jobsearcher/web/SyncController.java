package com.jobsearcher.web;

import com.jobsearcher.service.SyncService;
import com.jobsearcher.web.sync.SyncRequest;
import com.jobsearcher.web.sync.SyncResponse;
import com.jobsearcher.web.sync.VacancyDto;
import org.springframework.http.ResponseEntity;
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

    /** Read-only current state of one vacancy — backs Android's long-press "Reload" action. */
    @GetMapping("/job/{jobId}")
    public ResponseEntity<VacancyDto> getVacancy(@PathVariable String jobId) {
        VacancyDto dto = syncService.getVacancy(jobId);
        return dto != null ? ResponseEntity.ok(dto) : ResponseEntity.notFound().build();
    }
}

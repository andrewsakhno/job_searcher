package com.jobsearcher.web;

import com.jobsearcher.manager.DeviceLogManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.service.PushNotificationService;
import com.jobsearcher.service.SyncService;
import com.jobsearcher.web.sync.SyncRequest;
import com.jobsearcher.web.sync.SyncResponse;
import com.jobsearcher.web.sync.VacancyDto;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Map;

@RestController
@RequestMapping("/api/sync")
public class SyncController {

    private final SyncService syncService;
    private final DeviceLogManager deviceLogManager;
    private final JsPropertyManager jsPropertyManager;

    public SyncController(SyncService syncService, DeviceLogManager deviceLogManager, JsPropertyManager jsPropertyManager) {
        this.syncService = syncService;
        this.deviceLogManager = deviceLogManager;
        this.jsPropertyManager = jsPropertyManager;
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

    /** Android's "Share log" settings action — stores the uploaded logcat capture for later download via {@code GET /device-log} in a browser. */
    @PostMapping("/log")
    public ResponseEntity<Void> uploadLog(@RequestParam("file") MultipartFile file) throws IOException {
        deviceLogManager.saveLatest(file.getOriginalFilename(), file.getBytes());
        return ResponseEntity.ok().build();
    }

    /**
     * Registers/refreshes the Android app's FCM token, called from {@code FcmService#onNewToken} (app
     * install, token rotation, or reinstall) — same single-row-overwrite idiom as {@link #uploadLog},
     * one candidate/one phone. Consumed by {@link PushNotificationService}.
     */
    @PostMapping("/push-token")
    public ResponseEntity<Void> registerPushToken(@RequestBody Map<String, String> body) {
        String token = body.get("token");
        if (token == null || token.isBlank()) {
            return ResponseEntity.badRequest().build();
        }
        jsPropertyManager.save(new JsProperty(PushNotificationService.DEVICE_TOKEN_KEY, token));
        return ResponseEntity.ok().build();
    }
}

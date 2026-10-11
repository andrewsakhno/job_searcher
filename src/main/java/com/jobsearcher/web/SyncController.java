package com.jobsearcher.web;

import com.jobsearcher.manager.DeviceLogManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.service.PushNotificationService;
import com.jobsearcher.service.SyncService;
import com.jobsearcher.sync.SyncExchangeService;
import com.jobsearcher.web.sync.ExchangeRequest;
import com.jobsearcher.web.sync.ExchangeResponse;
import com.jobsearcher.web.sync.FacebookPostDto;
import com.jobsearcher.web.sync.FacebookPostsSyncRequest;
import com.jobsearcher.web.sync.SyncRequest;
import com.jobsearcher.web.sync.SyncResponse;
import com.jobsearcher.web.sync.VacancyDto;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/sync")
public class SyncController {

    private final SyncService syncService;
    private final SyncExchangeService exchangeService;
    private final DeviceLogManager deviceLogManager;
    private final JsPropertyManager jsPropertyManager;

    public SyncController(SyncService syncService, SyncExchangeService exchangeService,
                          DeviceLogManager deviceLogManager, JsPropertyManager jsPropertyManager) {
        this.syncService = syncService;
        this.exchangeService = exchangeService;
        this.deviceLogManager = deviceLogManager;
        this.jsPropertyManager = jsPropertyManager;
    }

    @GetMapping("/ping")
    public Map<String, String> ping() {
        return Map.of("service", "job-searcher");
    }

    /**
     * Outbox/inbox transport for vacancies and Facebook posts: stores the device's records (acking
     * them), drops what the device acked, optionally answers a reconcile, and returns the next batch
     * of server records. Applying received records happens later in {@code SyncInboxProcessor}.
     */
    @PostMapping("/exchange")
    public ExchangeResponse exchange(@RequestBody ExchangeRequest request) {
        return exchangeService.exchange(request);
    }

    @PostMapping
    public SyncResponse sync(@RequestBody SyncRequest request) {
        return syncService.sync(request);
    }

    /**
     * Scoped sync for the Android FB Groups tab's pull-to-refresh: pushes swiped-away/hidden/useful
     * post ids and returns a fresh {@code facebookPosts} snapshot only — unlike {@link #sync}, this
     * never touches vacancies/notes/filters/etc., so a pull-down on that tab can't accidentally
     * push/pull unrelated pending state queued elsewhere in the app. Also kicks off relevance
     * recalculation for exactly the posts whose status just changed (see {@code SyncService#syncFacebookPosts}).
     */
    @PostMapping("/facebook-posts")
    public List<FacebookPostDto> syncFacebookPosts(@RequestBody(required = false) FacebookPostsSyncRequest request) {
        return syncService.syncFacebookPosts(request != null ? request : new FacebookPostsSyncRequest());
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

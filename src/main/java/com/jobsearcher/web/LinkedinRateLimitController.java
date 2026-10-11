package com.jobsearcher.web;

import com.jobsearcher.service.LinkedinRateLimiter;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** Settings endpoint for {@link LinkedinRateLimiter}, edited from the `/llm-config` page. */
@RestController
public class LinkedinRateLimitController {

    private final LinkedinRateLimiter limiter;

    public LinkedinRateLimitController(LinkedinRateLimiter limiter) {
        this.limiter = limiter;
    }

    @GetMapping("/api/linkedin-rate-limit")
    public Map<String, Object> get() {
        return Map.of(
                "clicksPerBatch", limiter.getClicksPerBatch(),
                "intervalSecs", limiter.getIntervalSecs(),
                "batchPausesMinutes", limiter.getBatchPausesMinutes());
    }

    @PutMapping("/api/linkedin-rate-limit")
    public ResponseEntity<?> save(@RequestBody Map<String, Object> body) {
        try {
            long clicksPerBatch = Long.parseLong(String.valueOf(body.get("clicksPerBatch")).trim());
            long intervalSecs = Long.parseLong(String.valueOf(body.get("intervalSecs")).trim());
            List<Long> pauses = LinkedinRateLimiter.parsePauses(String.valueOf(body.get("batchPausesMinutes")));
            if (clicksPerBatch <= 0 || intervalSecs <= 0 || pauses.isEmpty()) throw new NumberFormatException();
            limiter.save(clicksPerBatch, intervalSecs, String.join(",", pauses.stream().map(String::valueOf).toList()));
            return ResponseEntity.noContent().build();
        } catch (NumberFormatException e) {
            return ResponseEntity.badRequest().body(Map.of("error",
                    "clicksPerBatch and intervalSecs must be positive numbers; batchPausesMinutes a comma list of positive numbers"));
        }
    }
}

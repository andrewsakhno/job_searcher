package com.jobsearcher.web;

import com.jobsearcher.manager.DeviceLogManager;
import com.jobsearcher.model.DeviceLog;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;

/** Browser-facing counterpart to {@link SyncController#uploadLog}: turns the last log the Android app pushed into an ordinary file download. */
@RestController
public class DeviceLogController {

    private final DeviceLogManager deviceLogManager;

    public DeviceLogController(DeviceLogManager deviceLogManager) {
        this.deviceLogManager = deviceLogManager;
    }

    @GetMapping("/device-log")
    public ResponseEntity<byte[]> download() {
        DeviceLog log = deviceLogManager.findLatest().orElse(null);
        if (log == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body("No device log has been shared yet".getBytes(StandardCharsets.UTF_8));
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.TEXT_PLAIN);
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename(log.getFilename(), StandardCharsets.UTF_8).build());
        return new ResponseEntity<>(log.getContent(), headers, HttpStatus.OK);
    }
}

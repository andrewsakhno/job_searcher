package com.jobsearcher.manager;

import com.jobsearcher.model.DeviceLog;
import com.jobsearcher.repository.DeviceLogRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;

@Component
public class DeviceLogManager {

    private final DeviceLogRepository repository;

    public DeviceLogManager(DeviceLogRepository repository) {
        this.repository = repository;
    }

    /** Overwrites the single stored device log — the Android app always uploads its whole current logcat capture, never a delta. The table only ever holds one row, so an IDENTITY id is left to auto-generate rather than pinned. */
    @Transactional
    public void saveLatest(String filename, byte[] content) {
        DeviceLog log = repository.findAll().stream().findFirst().orElseGet(DeviceLog::new);
        log.setFilename(filename == null || filename.isBlank() ? "device.log" : filename);
        log.setContent(content);
        log.setUploadedAt(LocalDateTime.now());
        repository.save(log);
    }

    @Transactional(readOnly = true)
    public Optional<DeviceLog> findLatest() {
        return repository.findAll().stream().findFirst();
    }
}

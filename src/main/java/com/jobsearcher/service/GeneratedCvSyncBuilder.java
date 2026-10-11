package com.jobsearcher.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.manager.GeneratedCvManager;
import com.jobsearcher.model.GeneratedCv;
import com.jobsearcher.repository.GeneratedCvRepository.CvStamp;
import com.jobsearcher.web.sync.GeneratedCvDto;
import org.springframework.stereotype.Component;

import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/** Builds the CV-PDF delta of a sync response: only CVs whose stamp differs from the client's file cache. */
@Component
public class GeneratedCvSyncBuilder {

    /** Caps response size; remaining CVs follow on subsequent syncs. */
    static final int MAX_CVS_PER_SYNC = 8;
    private static final String FALLBACK_NAME = "CV";

    private final GeneratedCvManager generatedCvManager;
    private final ObjectMapper objectMapper;

    public GeneratedCvSyncBuilder(GeneratedCvManager generatedCvManager, ObjectMapper objectMapper) {
        this.generatedCvManager = generatedCvManager;
        this.objectMapper = objectMapper;
    }

    public List<GeneratedCvDto> build(Map<String, Long> clientStamps) {
        List<GeneratedCvDto> result = new ArrayList<>();
        for (CvStamp stamp : generatedCvManager.findSyncableStamps()) {
            if (result.size() >= MAX_CVS_PER_SYNC) break;
            long serverStamp = toStamp(stamp);
            Long clientStamp = clientStamps == null ? null : clientStamps.get(stamp.getJobId());
            if (clientStamp != null && clientStamp == serverStamp) continue;
            generatedCvManager.findByJobId(stamp.getJobId())
                    .filter(cv -> cv.getPdfBytes() != null && cv.getPdfBytes().length > 0)
                    .ifPresent(cv -> result.add(new GeneratedCvDto(
                            cv.getJobId(), serverStamp, candidateName(cv),
                            Base64.getEncoder().encodeToString(cv.getPdfBytes()))));
        }
        return result;
    }

    private long toStamp(CvStamp stamp) {
        return stamp.getUpdatedAt() == null ? 0L : stamp.getUpdatedAt().toInstant(ZoneOffset.UTC).toEpochMilli();
    }

    private String candidateName(GeneratedCv cv) {
        try {
            String name = objectMapper.readTree(cv.getContentJson()).path("name").asText("");
            return name.isBlank() ? FALLBACK_NAME : name;
        } catch (Exception e) {
            return FALLBACK_NAME;
        }
    }
}

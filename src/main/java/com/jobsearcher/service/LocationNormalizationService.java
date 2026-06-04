package com.jobsearcher.service;

import com.jobsearcher.config.JobSearcherProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class LocationNormalizationService {

    private static final Logger log = LoggerFactory.getLogger(LocationNormalizationService.class);

    private final Map<String, String> aliasToKey;
    private final Set<String> unknownValues = ConcurrentHashMap.newKeySet();

    public LocationNormalizationService(JobSearcherProperties props) {
        Map<String, String> map = new LinkedHashMap<>();
        props.getLocationNormalization().forEach((key, aliases) ->
                aliases.forEach(a -> map.put(a.toLowerCase().trim(), key)));
        this.aliasToKey = Collections.unmodifiableMap(map);
    }

    /**
     * Returns the canonical key for a work-mode value (e.g. "Hybrydowo" → "Hybrid"),
     * or empty if the value is blank or unrecognized. Unrecognized non-blank values are
     * collected for later reporting via {@link #drainUnknown()}.
     */
    public Optional<String> normalize(String value) {
        if (value == null || value.isBlank()) return Optional.empty();
        String key = aliasToKey.get(value.toLowerCase().trim());
        if (key == null) unknownValues.add(value);
        return Optional.ofNullable(key);
    }

    /**
     * Returns all unrecognized values collected since the last call, then clears them.
     * Logs a WARN if the set is non-empty.
     */
    public Set<String> drainUnknown() {
        if (unknownValues.isEmpty()) return Set.of();
        Set<String> result = new HashSet<>(unknownValues);
        unknownValues.clear();
        log.warn("Unrecognized location work-mode values (add to location-normalization in application.yml): {}", result);
        return result;
    }
}

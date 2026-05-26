package com.jobsearcher.service;

import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.repository.JsPropertyRepository;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.List;

@Service
public class FilterConfigService {

    public static final String PROP_SMART_FILTER = "smart_filter";

    private final JsPropertyRepository propertiesRepository;
    private final JobSearcherProperties properties;

    public FilterConfigService(JsPropertyRepository propertiesRepository, JobSearcherProperties properties) {
        this.propertiesRepository = propertiesRepository;
        this.properties = properties;
    }

    /** Returns DB filter string if persisted, otherwise falls back to application.yml value. */
    public String getEffectiveFilter() {
        return propertiesRepository.findById(PROP_SMART_FILTER)
                .map(JsProperty::getValue)
                .orElse(properties.getSearch().getFilter());
    }

    public boolean isFilterInDb() {
        return propertiesRepository.existsById(PROP_SMART_FILTER);
    }

    public String getConfigFilter() {
        return properties.getSearch().getFilter();
    }

    /** Splits filter string by comma and drops tokens that contain no letters or digits. */
    public static List<String> parseValidTokens(String filterStr) {
        if (filterStr == null || filterStr.isBlank()) return List.of();
        return Arrays.stream(filterStr.split(","))
                .map(String::trim)
                .filter(s -> s.codePoints().anyMatch(Character::isLetterOrDigit))
                .toList();
    }
}

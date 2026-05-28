package com.jobsearcher.web;

import com.jobsearcher.manager.FilterStateManager;
import com.jobsearcher.model.FilterState;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@RestController
@RequestMapping("/api/properties")
public class PropertyApiController {

    private static final Set<String> ALLOWED_FILTER_NAMES =
            Set.of("companies", "locations", "sources", "skills", "actions", "titles");

    private final FilterStateManager filterStateManager;

    public PropertyApiController(FilterStateManager filterStateManager) {
        this.filterStateManager = filterStateManager;
    }

    @DeleteMapping("/filter-states")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resetAllFilterStates() {
        filterStateManager.deleteAll();
    }

    @PostMapping("/filter-state/{name}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void saveFilterState(@PathVariable String name, @RequestBody Map<String, String> body) {
        if (!ALLOWED_FILTER_NAMES.contains(name)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown filter name: " + name);
        }
        String value = body.getOrDefault("value", "");
        boolean preferred = "true".equals(body.get("preferred"));
        String existing = filterStateManager.findById(name).map(FilterState::getValue).orElse(null);
        if (Objects.equals(existing, value)) return;
        FilterState fs = new FilterState(name, value, LocalDateTime.now());
        fs.setPreferred(preferred);
        filterStateManager.save(fs);
    }
}

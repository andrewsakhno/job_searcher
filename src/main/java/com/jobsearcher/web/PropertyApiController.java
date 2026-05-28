package com.jobsearcher.web;

import com.jobsearcher.model.FilterState;
import com.jobsearcher.repository.FilterStateRepository;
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

    private final FilterStateRepository filterStateRepository;

    public PropertyApiController(FilterStateRepository filterStateRepository) {
        this.filterStateRepository = filterStateRepository;
    }

    @DeleteMapping("/filter-states")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resetAllFilterStates() {
        filterStateRepository.deleteAll();
    }

    @PostMapping("/filter-state/{name}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void saveFilterState(@PathVariable String name, @RequestBody Map<String, String> body) {
        if (!ALLOWED_FILTER_NAMES.contains(name)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown filter name: " + name);
        }
        String value = body.getOrDefault("value", "");
        String existing = filterStateRepository.findById(name).map(FilterState::getValue).orElse(null);
        if (Objects.equals(existing, value)) return;
        filterStateRepository.save(new FilterState(name, value, LocalDateTime.now()));
    }
}

package com.jobsearcher.manager;

import com.jobsearcher.model.ModelOverride;
import com.jobsearcher.repository.ModelOverrideRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Service
@Transactional
public class ModelOverrideManager {

    private final ModelOverrideRepository repository;

    public ModelOverrideManager(ModelOverrideRepository repository) {
        this.repository = repository;
    }

    public Optional<String> findValueByKey(String key) {
        return repository.findByKey(key).map(ModelOverride::getValue);
    }

    /** Upserts by {@code key} (not by id — the row's id is an internal identity, not part of the key/value contract). */
    public void save(String key, String value) {
        ModelOverride entity = repository.findByKey(key).orElseGet(() -> new ModelOverride(key, null));
        entity.setValue(value);
        repository.save(entity);
    }
}

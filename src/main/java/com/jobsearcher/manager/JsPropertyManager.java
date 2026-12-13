package com.jobsearcher.manager;

import com.jobsearcher.model.JsProperty;
import com.jobsearcher.repository.JsPropertyRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Service
@Transactional
public class JsPropertyManager {

    private final JsPropertyRepository repository;

    public JsPropertyManager(JsPropertyRepository repository) {
        this.repository = repository;
    }

    public Optional<JsProperty> findById(String key) {
        return repository.findById(key);
    }

    public JsProperty save(JsProperty property) {
        return repository.save(property);
    }

    public void deleteById(String key) {
        repository.deleteById(key);
    }
}

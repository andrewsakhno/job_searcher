package com.jobsearcher.manager;

import com.jobsearcher.model.LinkedinContactClassification;
import com.jobsearcher.repository.LinkedinContactClassificationRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/** Backs the candidate-curated {@code key: value} classification map — see {@link LinkedinContactClassification}. */
@Component
public class LinkedinContactClassificationManager {

    private final LinkedinContactClassificationRepository repository;

    public LinkedinContactClassificationManager(LinkedinContactClassificationRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public LinkedinContactClassification upsert(String threadId, String key, String value) {
        return repository.findByThreadIdAndKey(threadId, key)
                .map(existing -> { existing.setValue(value); return existing; })
                .orElseGet(() -> repository.save(new LinkedinContactClassification(threadId, key, value)));
    }

    @Transactional(readOnly = true)
    public List<LinkedinContactClassification> findByThreadId(String threadId) {
        return repository.findByThreadIdOrderByCreatedAtAsc(threadId);
    }

    @Transactional
    public void delete(String threadId, String key) {
        repository.deleteByThreadIdAndKey(threadId, key);
    }

    /** Called when a {@link com.jobsearcher.model.LinkedinManagedContact} is deleted, see {@link LinkedinManagedContactManager#delete}. */
    @Transactional
    public void deleteAll(String threadId) {
        repository.deleteByThreadId(threadId);
    }
}

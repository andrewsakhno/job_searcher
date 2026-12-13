package com.jobsearcher.manager;

import com.jobsearcher.model.SentEmail;
import com.jobsearcher.repository.SentEmailRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Thin {@code @Transactional} wrapper around {@link SentEmailRepository}. */
@Component
public class SentEmailManager {

    private final SentEmailRepository repository;

    public SentEmailManager(SentEmailRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public SentEmail record(SentEmail email) {
        return repository.save(email);
    }
}

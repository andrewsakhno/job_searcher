package com.jobsearcher.manager;

import com.jobsearcher.model.BrowserAgentLog;
import com.jobsearcher.repository.BrowserAgentLogRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Persists what the Browser Agent could not do — see {@link BrowserAgentLog}'s Javadoc for why. */
@Component
public class BrowserAgentLogManager {

    private final BrowserAgentLogRepository repository;

    public BrowserAgentLogManager(BrowserAgentLogRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public BrowserAgentLog create(String goal, String url, String message) {
        return repository.save(new BrowserAgentLog(goal, url, message));
    }
}

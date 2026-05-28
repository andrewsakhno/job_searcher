package com.jobsearcher.manager;

import com.jobsearcher.model.SearchRun;
import com.jobsearcher.repository.SearchRunRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Service
@Transactional
public class SearchRunManager {

    private final SearchRunRepository repository;

    public SearchRunManager(SearchRunRepository repository) {
        this.repository = repository;
    }

    public SearchRun save(SearchRun run) {
        return repository.save(run);
    }

    public Optional<SearchRun> findTopByOrderByRunAtDesc() {
        return repository.findTopByOrderByRunAtDesc();
    }
}

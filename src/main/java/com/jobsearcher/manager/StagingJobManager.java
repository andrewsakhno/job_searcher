package com.jobsearcher.manager;

import com.jobsearcher.model.JobPosting;
import com.jobsearcher.repository.StagingJobRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@Transactional
public class StagingJobManager {

    private final StagingJobRepository repository;

    public StagingJobManager(StagingJobRepository repository) {
        this.repository = repository;
    }

    public void ensureTable(String key) {
        repository.ensureTable(key);
    }

    public long count(String key) {
        return repository.count(key);
    }

    public void insertAll(String key, List<JobPosting> jobs) {
        repository.insertAll(key, jobs);
    }

    public List<JobPosting> readAll(String key) {
        return repository.readAll(key);
    }

    public void truncate(String key) {
        repository.truncate(key);
    }
}

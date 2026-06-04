package com.jobsearcher.manager;

import com.jobsearcher.model.JobPosting;
import com.jobsearcher.repository.JobPostingRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Service
@Transactional
public class JobPostingManager {

    private final JobPostingRepository repository;

    public JobPostingManager(JobPostingRepository repository) {
        this.repository = repository;
    }

    public long count(Specification<JobPosting> spec) {
        return repository.count(spec);
    }

    public Optional<JobPosting> findByJobId(String jobId) {
        return repository.findByJobId(jobId);
    }

    public JobPosting save(JobPosting job) {
        return repository.save(job);
    }

    public Page<JobPosting> findAll(Specification<JobPosting> spec, Pageable pageable) {
        return repository.findAll(spec, pageable);
    }

    public List<JobPosting> findAll(Specification<JobPosting> spec) {
        return repository.findAll(spec);
    }

    public List<String> findDistinctCompanies(String keyword) {
        return repository.findDistinctCompanies(keyword);
    }

    public List<String> findDistinctSources(String keyword) {
        return repository.findDistinctSources(keyword);
    }

    public List<String> findDistinctLocations(String keyword) {
        return repository.findDistinctLocations(keyword);
    }

    public List<String> findDistinctSkills(String keyword) {
        return repository.findDistinctSkills(keyword);
    }

    public int compact(Specification<JobPosting> spec) {
        List<JobPosting> toDelete = repository.findAll(spec);
        repository.deleteAll(toDelete);
        return toDelete.size();
    }

}

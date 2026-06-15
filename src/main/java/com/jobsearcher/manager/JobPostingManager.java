package com.jobsearcher.manager;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class JobPostingManager {

//    private final JobPostingRepository repository;
//    private final ArchivedJobPostingRepository archivedRepository;
//
//    public JobPostingManager(JobPostingRepository repository,
//                             ArchivedJobPostingRepository archivedRepository) {
//        this.repository = repository;
//        this.archivedRepository = archivedRepository;
//    }
//
//    public long count(Specification<JobPosting> spec) {
//        return repository.count(spec);
//    }
//
//    public Optional<JobPosting> findByJobId(String jobId) {
//        return repository.findByJobId(jobId);
//    }
//
//    public JobPosting save(JobPosting job) {
//        return repository.save(job);
//    }
//
//    public Page<JobPosting> findAll(Specification<JobPosting> spec, Pageable pageable) {
//        return repository.findAll(spec, pageable);
//    }
//
//    public List<JobPosting> findAll(Specification<JobPosting> spec) {
//        return repository.findAll(spec);
//    }
//
//    public List<String> findDistinctCompanies(String keyword) {
//        return repository.findDistinctCompanies(keyword);
//    }
//
//    public List<String> findDistinctSources(String keyword) {
//        return repository.findDistinctSources(keyword);
//    }
//
//    public List<String> findDistinctLocations(String keyword) {
//        return repository.findDistinctLocations(keyword);
//    }
//
//    public List<String> findDistinctSkills(String keyword) {
//        return repository.findDistinctSkills(keyword);
//    }
//
//    public int compact(Specification<JobPosting> spec) {
//        List<JobPosting> toArchive = repository.findAll(spec);
//        for (JobPosting job : toArchive) {
//            archivedRepository.save(new ArchivedJobPosting(job));
//        }
//        repository.deleteAll(toArchive);
//        return toArchive.size();
//    }
//
//    public Optional<ArchivedJobPosting> findArchivedByJobId(String jobId) {
//        return archivedRepository.findByJobId(jobId);
//    }
//
//    public List<String> findArchivedExistingIds(List<String> ids) {
//        return archivedRepository.findExistingIds(ids);
//    }

}

package com.jobsearcher.manager;

import com.jobsearcher.model.CvMatchQueueEntry;
import com.jobsearcher.repository.CvMatchQueueRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
@Transactional
public class CvMatchQueueManager {

    private final CvMatchQueueRepository repository;

    public CvMatchQueueManager(CvMatchQueueRepository repository) {
        this.repository = repository;
    }

    public void enqueue(String jobId) {
        if (repository.existsById(jobId)) return;
        repository.save(new CvMatchQueueEntry(jobId, LocalDateTime.now()));
    }

    public List<CvMatchQueueEntry> findAllOrdered() {
        return repository.findAllByOrderByRequestedAtAsc();
    }

    public boolean isQueued(String jobId) {
        return repository.existsById(jobId);
    }

    public void remove(String jobId) {
        repository.deleteById(jobId);
    }

    public void clear() {
        repository.deleteAll();
    }
}

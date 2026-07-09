package com.jobsearcher.repository;

import com.jobsearcher.model.CvMatchQueueEntry;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface CvMatchQueueRepository extends JpaRepository<CvMatchQueueEntry, String> {
    List<CvMatchQueueEntry> findAllByOrderByRequestedAtAsc();
}

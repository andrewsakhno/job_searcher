package com.jobsearcher.repository;

import com.jobsearcher.model.LinkedinContactClassification;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface LinkedinContactClassificationRepository extends JpaRepository<LinkedinContactClassification, Long> {

    List<LinkedinContactClassification> findByThreadIdOrderByCreatedAtAsc(String threadId);

    Optional<LinkedinContactClassification> findByThreadIdAndKey(String threadId, String key);

    void deleteByThreadIdAndKey(String threadId, String key);

    void deleteByThreadId(String threadId);
}

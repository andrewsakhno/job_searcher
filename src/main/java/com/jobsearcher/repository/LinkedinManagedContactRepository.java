package com.jobsearcher.repository;

import com.jobsearcher.model.LinkedinManagedContact;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface LinkedinManagedContactRepository extends JpaRepository<LinkedinManagedContact, Long> {

    Optional<LinkedinManagedContact> findByThreadId(String threadId);

    boolean existsByThreadId(String threadId);

    List<LinkedinManagedContact> findAllByOrderByLastMessageAtDesc();
}

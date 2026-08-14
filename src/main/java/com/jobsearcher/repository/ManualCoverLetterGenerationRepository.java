package com.jobsearcher.repository;

import com.jobsearcher.model.ManualCoverLetterGeneration;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface ManualCoverLetterGenerationRepository extends JpaRepository<ManualCoverLetterGeneration, Long> {

    Optional<ManualCoverLetterGeneration> findByDescriptionHash(String descriptionHash);

    void deleteByDescriptionHash(String descriptionHash);
}

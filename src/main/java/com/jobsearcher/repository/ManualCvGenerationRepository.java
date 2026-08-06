package com.jobsearcher.repository;

import com.jobsearcher.model.ManualCvGeneration;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface ManualCvGenerationRepository extends JpaRepository<ManualCvGeneration, Long> {

    Optional<ManualCvGeneration> findByDescriptionHash(String descriptionHash);

    void deleteByDescriptionHash(String descriptionHash);
}

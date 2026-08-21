package com.jobsearcher.repository;

import com.jobsearcher.model.GeneratedCvBase;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface GeneratedCvBaseRepository extends JpaRepository<GeneratedCvBase, Long> {

    Optional<GeneratedCvBase> findByStateHashAndLanguageAndProvider(String stateHash, String language, String provider);
}

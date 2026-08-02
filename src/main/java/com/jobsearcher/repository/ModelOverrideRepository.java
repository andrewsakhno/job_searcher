package com.jobsearcher.repository;

import com.jobsearcher.model.ModelOverride;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface ModelOverrideRepository extends JpaRepository<ModelOverride, Long> {
    Optional<ModelOverride> findByKey(String key);
}

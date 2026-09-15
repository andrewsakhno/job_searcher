package com.jobsearcher.repository;

import com.jobsearcher.model.ApplyFlowStatus;
import com.jobsearcher.model.ApplyFlowVariant;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ApplyFlowVariantRepository extends JpaRepository<ApplyFlowVariant, Long> {

    Optional<ApplyFlowVariant> findByPlatformKeyAndDomain(String platformKey, String domain);

    List<ApplyFlowVariant> findByPlatformKeyOrderByLastUsedAtDesc(String platformKey);

    List<ApplyFlowVariant> findByStatus(ApplyFlowStatus status);
}

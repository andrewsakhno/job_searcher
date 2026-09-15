package com.jobsearcher.repository;

import com.jobsearcher.model.ApplyFlow;
import com.jobsearcher.model.ApplyFlowStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ApplyFlowRepository extends JpaRepository<ApplyFlow, Long> {

    Optional<ApplyFlow> findByPlatformKey(String platformKey);

    List<ApplyFlow> findByStatusOrderByLastBrokenAtAsc(ApplyFlowStatus status);

    List<ApplyFlow> findByStatus(ApplyFlowStatus status);
}

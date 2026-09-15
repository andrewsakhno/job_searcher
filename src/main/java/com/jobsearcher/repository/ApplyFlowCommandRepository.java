package com.jobsearcher.repository;

import com.jobsearcher.model.ApplyFlowCommand;
import com.jobsearcher.model.ApplyFlowCommandStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

public interface ApplyFlowCommandRepository extends JpaRepository<ApplyFlowCommand, Long> {

    List<ApplyFlowCommand> findByStatusOrderByCreatedAtAsc(ApplyFlowCommandStatus status);

    /** Atomic claim, same shape as {@code ChatControlCommandRepository#claim}: flips PENDING -> CLAIMED only if still PENDING. */
    @Transactional
    @Modifying
    @Query("update ApplyFlowCommand c set c.status = com.jobsearcher.model.ApplyFlowCommandStatus.CLAIMED "
            + "where c.id = :id and c.status = com.jobsearcher.model.ApplyFlowCommandStatus.PENDING")
    int claim(@Param("id") Long id);
}

package com.jobsearcher.repository;

import com.jobsearcher.model.ExternalLlmRequest;
import com.jobsearcher.model.ExternalLlmRequestStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface ExternalLlmRequestRepository extends JpaRepository<ExternalLlmRequest, Long> {

    List<ExternalLlmRequest> findByStatusOrderByCreatedAtAsc(ExternalLlmRequestStatus status, Pageable pageable);

    List<ExternalLlmRequest> findByStatusAndRequestTypeOrderByCreatedAtAsc(ExternalLlmRequestStatus status,
                                                                          String requestType, Pageable pageable);

    List<ExternalLlmRequest> findAllByOrderByCreatedAtDesc(Pageable pageable);

    List<ExternalLlmRequest> findByStatusOrderByCreatedAtDesc(ExternalLlmRequestStatus status, Pageable pageable);

    boolean existsByRequestTypeAndJobIdAndStatusIn(String requestType, String jobId,
                                                   java.util.Collection<ExternalLlmRequestStatus> statuses);

    @Query("select r.status, r.requestType, count(r) from ExternalLlmRequest r group by r.status, r.requestType")
    List<Object[]> countByStatusAndType();

    /** Atomic claim: PENDING -> CLAIMED only if still PENDING, so two external clients never take the same request. */
    @Modifying
    @Query("update ExternalLlmRequest r set r.status = com.jobsearcher.model.ExternalLlmRequestStatus.CLAIMED, "
            + "r.claimedAt = :now where r.id = :id and r.status = com.jobsearcher.model.ExternalLlmRequestStatus.PENDING")
    int claim(@Param("id") Long id, @Param("now") LocalDateTime now);

    /** Returns requests claimed before {@code cutoff} (abandoned by their external client) to PENDING. */
    @Modifying
    @Query("update ExternalLlmRequest r set r.status = com.jobsearcher.model.ExternalLlmRequestStatus.PENDING, "
            + "r.claimedAt = null where r.status = com.jobsearcher.model.ExternalLlmRequestStatus.CLAIMED "
            + "and r.claimedAt < :cutoff")
    int releaseStaleClaims(@Param("cutoff") LocalDateTime cutoff);
}

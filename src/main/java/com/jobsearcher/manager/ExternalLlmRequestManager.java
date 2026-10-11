package com.jobsearcher.manager;

import com.jobsearcher.model.ExternalLlmOrigin;
import com.jobsearcher.model.ExternalLlmRequest;
import com.jobsearcher.model.ExternalLlmRequestStatus;
import com.jobsearcher.repository.ExternalLlmRequestRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** Transactional wrapper around {@code external_llm_requests}; see {@code ExternalLlmService}. */
@Service
@Transactional
public class ExternalLlmRequestManager {

    private static final int CLAIM_CANDIDATES = 5;

    private final ExternalLlmRequestRepository repository;

    public ExternalLlmRequestManager(ExternalLlmRequestRepository repository) {
        this.repository = repository;
    }

    public ExternalLlmRequest create(String requestType, String jobId, String payloadJson, String prompt,
                                     ExternalLlmOrigin origin) {
        return repository.save(new ExternalLlmRequest(requestType, jobId, payloadJson, prompt, origin));
    }

    public ExternalLlmRequest save(ExternalLlmRequest request) {
        return repository.save(request);
    }

    @Transactional(readOnly = true)
    public Optional<ExternalLlmRequest> findById(Long id) {
        return repository.findById(id);
    }

    @Transactional(readOnly = true)
    public List<ExternalLlmRequest> list(ExternalLlmRequestStatus status, int limit) {
        PageRequest page = PageRequest.of(0, limit);
        return status == null ? repository.findAllByOrderByCreatedAtDesc(page)
                : repository.findByStatusOrderByCreatedAtDesc(status, page);
    }

    @Transactional(readOnly = true)
    public List<Object[]> countByStatusAndType() {
        return repository.countByStatusAndType();
    }

    /** Atomically claims the oldest PENDING request (optionally of one type); empty if none or every race was lost. */
    public Optional<ExternalLlmRequest> claimNext(String requestType) {
        PageRequest page = PageRequest.of(0, CLAIM_CANDIDATES);
        List<ExternalLlmRequest> candidates = requestType == null
                ? repository.findByStatusOrderByCreatedAtAsc(ExternalLlmRequestStatus.PENDING, page)
                : repository.findByStatusAndRequestTypeOrderByCreatedAtAsc(ExternalLlmRequestStatus.PENDING,
                        requestType, page);
        for (ExternalLlmRequest candidate : candidates) {
            if (repository.claim(candidate.getId(), LocalDateTime.now()) == 1) {
                return repository.findById(candidate.getId());
            }
        }
        return Optional.empty();
    }

    /** {@code true} if a not-yet-finished request of this type already exists for the job (parking dedup). */
    @Transactional(readOnly = true)
    public boolean existsActive(String requestType, String jobId) {
        return repository.existsByRequestTypeAndJobIdAndStatusIn(requestType, jobId, List.of(
                ExternalLlmRequestStatus.PENDING, ExternalLlmRequestStatus.CLAIMED, ExternalLlmRequestStatus.APPLYING));
    }

    public int releaseStaleClaims(LocalDateTime cutoff) {
        return repository.releaseStaleClaims(cutoff);
    }
}

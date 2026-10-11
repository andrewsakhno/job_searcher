package com.jobsearcher.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.manager.ExternalLlmRequestManager;
import com.jobsearcher.model.ExternalLlmRequest;
import com.jobsearcher.model.ExternalLlmRequestStatus;
import com.jobsearcher.model.ExternalReturnFlag;
import com.jobsearcher.service.RateLimiterService.RequestType;
import com.jobsearcher.service.llm.ExternalLlmDeferredException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The external-model side of the LLM queue: lists/claims requests parked by
 * {@link RateLimiterService} (see {@link ExternalLlmPolicy}), accepts the external model's JSON
 * envelope ({@link ExternalLlmEnvelope}), stores it in {@code external_llm_requests.result_json} and
 * applies it by replaying the original handler with the supplied answer, so all per-type parsing and
 * persistence runs unchanged. Exposed to the model as the {@code llm_queue_*} MCP tools.
 */
@Service
public class ExternalLlmService {

    private static final Logger log = LoggerFactory.getLogger(ExternalLlmService.class);

    private static final int MAX_LIST_LIMIT = 50;
    private static final int DEFAULT_LIST_LIMIT = 20;
    private static final long STALE_CLAIM_MINUTES = 30;
    private static final long STALE_SWEEP_MILLIS = 5 * 60 * 1000L;

    private static final Set<ExternalLlmRequestStatus> TERMINAL_STATUSES = EnumSet.of(
            ExternalLlmRequestStatus.DONE, ExternalLlmRequestStatus.NEEDS_INPUT, ExternalLlmRequestStatus.REJECTED,
            ExternalLlmRequestStatus.ERROR, ExternalLlmRequestStatus.CANCELLED);

    private final ExternalLlmRequestManager manager;
    private final RateLimiterService rateLimiterService;
    private final ExternalLlmPolicy policy;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public ExternalLlmService(ExternalLlmRequestManager manager, RateLimiterService rateLimiterService,
                              ExternalLlmPolicy policy) {
        this.manager = manager;
        this.rateLimiterService = rateLimiterService;
        this.policy = policy;
    }

    /** Counts per status and per type, the current mode, and whether the active provider could serve requests itself. */
    public Map<String, Object> status() {
        Map<String, Long> byStatus = new LinkedHashMap<>();
        Map<String, Map<String, Long>> byType = new LinkedHashMap<>();
        for (Object[] row : manager.countByStatusAndType()) {
            String status = String.valueOf(row[0]);
            String type = String.valueOf(row[1]);
            long count = ((Number) row[2]).longValue();
            byStatus.merge(status, count, Long::sum);
            byType.computeIfAbsent(type, t -> new LinkedHashMap<>()).merge(status, count, Long::sum);
        }
        var engine = rateLimiterService.getEngine();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", policy.getMode().name());
        out.put("eligibleTypes", policy.getEligibleTypes().stream().map(Enum::name).sorted().toList());
        out.put("providerConfigured", engine.isConfigured());
        out.put("providerInCooldown", engine.isQuotaExhausted());
        out.put("byStatus", byStatus);
        out.put("byType", byType);
        return out;
    }

    /** Metadata of recent requests (no prompt text), newest first. */
    public List<Map<String, Object>> list(String statusName, String type, Integer limit) {
        ExternalLlmRequestStatus status = statusName == null || statusName.isBlank() ? null
                : ExternalLlmRequestStatus.valueOf(statusName.trim().toUpperCase());
        int effective = limit == null ? DEFAULT_LIST_LIMIT : Math.max(1, Math.min(limit, MAX_LIST_LIMIT));
        // The type filter is applied after fetching: the table is small and the list is capped.
        return manager.list(status, MAX_LIST_LIMIT * 4).stream()
                .filter(r -> type == null || type.isBlank() || r.getRequestType().equalsIgnoreCase(type.trim()))
                .limit(effective)
                .map(r -> view(r, false))
                .toList();
    }

    /** Atomically claims the oldest PENDING request and returns it including the prompt. */
    public Optional<Map<String, Object>> next(String type) {
        String normalized = type == null || type.isBlank() ? null : type.trim().toUpperCase();
        return manager.claimNext(normalized).map(r -> view(r, true));
    }

    /**
     * Stores the external model's raw JSON envelope and applies it. Malformed envelopes throw
     * {@link IllegalArgumentException} and leave the request CLAIMED so the model can retry.
     */
    public synchronized Map<String, Object> submit(Long id, String rawResult) throws Exception {
        ExternalLlmRequest request = require(id);
        if (request.getStatus() != ExternalLlmRequestStatus.CLAIMED) {
            throw new IllegalStateException("Request " + id + " is " + request.getStatus()
                    + ", not CLAIMED; claim it with llm_queue_next first");
        }
        ExternalLlmEnvelope.Parsed parsed = ExternalLlmEnvelope.parse(rawResult);
        request.setResultJson(rawResult);
        request.setReturnFlag(parsed.flag());

        String queueId = queueIdOf(request);
        if (parsed.flag() == ExternalReturnFlag.CANNOT_COMPLETE || parsed.flag() == ExternalReturnFlag.ERROR) {
            ExternalLlmRequestStatus terminal = parsed.flag() == ExternalReturnFlag.CANNOT_COMPLETE
                    ? ExternalLlmRequestStatus.REJECTED : ExternalLlmRequestStatus.ERROR;
            String reason = parsed.message() == null ? parsed.flag().name() : parsed.message();
            finish(request, terminal, reason);
            rateLimiterService.publishExternalFailure(queueId, "External model: " + reason);
            return view(request, false);
        }

        request.setStatus(ExternalLlmRequestStatus.APPLYING);
        manager.save(request);

        List<String> responses = readResponses(request);
        responses.add(parsed.answerText());
        try {
            RequestType type = RequestType.valueOf(request.getRequestType());
            Map<String, Object> outcome = rateLimiterService.replay(type, readPayload(request), responses);
            boolean needsInput = Boolean.TRUE.equals(outcome.get(RateLimiterService.NEEDS_INPUT_SENTINEL_KEY));
            request.setResponsesJson(objectMapper.writeValueAsString(responses));
            finish(request, needsInput ? ExternalLlmRequestStatus.NEEDS_INPUT : ExternalLlmRequestStatus.DONE, null);
            rateLimiterService.publishExternalOutcome(queueId, outcome);
        } catch (ExternalLlmDeferredException nextStep) {
            // The handler needs another LLM call: park it as the next step of the same request.
            request.setResponsesJson(objectMapper.writeValueAsString(responses));
            request.setStepIndex(request.getStepIndex() + 1);
            request.setPrompt(ExternalLlmEnvelope.wrapPrompt(nextStep.getPrompt()));
            request.setStatus(ExternalLlmRequestStatus.PENDING);
            request.setClaimedAt(null);
            manager.save(request);
            log.info("External LLM queue: request {} needs step {}", id, request.getStepIndex());
        } catch (Exception e) {
            log.warn("External LLM queue: applying request {} failed: {}", id, e.getMessage());
            finish(request, ExternalLlmRequestStatus.ERROR, e.getMessage());
            rateLimiterService.publishExternalFailure(queueId, e.getMessage());
        }
        return view(request, false);
    }

    /** Returns a CLAIMED request to PENDING (the external model gave up on it). */
    public Map<String, Object> release(Long id) {
        ExternalLlmRequest request = require(id);
        if (request.getStatus() != ExternalLlmRequestStatus.CLAIMED) {
            throw new IllegalStateException("Request " + id + " is " + request.getStatus() + ", not CLAIMED");
        }
        request.setStatus(ExternalLlmRequestStatus.PENDING);
        request.setClaimedAt(null);
        manager.save(request);
        return view(request, false);
    }

    /** Cancels a PENDING/CLAIMED request; the original pollers see it as failed. */
    public Map<String, Object> cancel(Long id) {
        ExternalLlmRequest request = require(id);
        if (TERMINAL_STATUSES.contains(request.getStatus()) || request.getStatus() == ExternalLlmRequestStatus.APPLYING) {
            throw new IllegalStateException("Request " + id + " is already " + request.getStatus());
        }
        finish(request, ExternalLlmRequestStatus.CANCELLED, "Cancelled");
        rateLimiterService.publishExternalFailure(queueIdOf(request), "Cancelled");
        return view(request, false);
    }

    /** Frees requests whose external client claimed them and never answered. */
    @Scheduled(fixedDelay = STALE_SWEEP_MILLIS)
    public void releaseStaleClaims() {
        int released = manager.releaseStaleClaims(LocalDateTime.now().minusMinutes(STALE_CLAIM_MINUTES));
        if (released > 0) log.info("External LLM queue: released {} stale claim(s)", released);
    }

    private void finish(ExternalLlmRequest request, ExternalLlmRequestStatus status, String error) {
        request.setStatus(status);
        request.setErrorMessage(error);
        request.setCompletedAt(LocalDateTime.now());
        manager.save(request);
    }

    private ExternalLlmRequest require(Long id) {
        return manager.findById(id).orElseThrow(() -> new IllegalArgumentException("No external LLM request with id " + id));
    }

    private Map<String, String> readPayload(ExternalLlmRequest request) throws Exception {
        return objectMapper.readValue(request.getPayloadJson(), new TypeReference<HashMap<String, String>>() {});
    }

    private List<String> readResponses(ExternalLlmRequest request) throws Exception {
        if (request.getResponsesJson() == null || request.getResponsesJson().isBlank()) return new ArrayList<>();
        return objectMapper.readValue(request.getResponsesJson(), new TypeReference<ArrayList<String>>() {});
    }

    private String queueIdOf(ExternalLlmRequest request) {
        try {
            return readPayload(request).get(RateLimiterService.QUEUE_ID_KEY);
        } catch (Exception e) {
            return null;
        }
    }

    private Map<String, Object> view(ExternalLlmRequest r, boolean withPrompt) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("type", r.getRequestType());
        m.put("jobId", r.getJobId());
        m.put("status", r.getStatus().name());
        m.put("origin", r.getOrigin().name());
        m.put("stepIndex", r.getStepIndex());
        m.put("returnFlag", r.getReturnFlag() == null ? null : r.getReturnFlag().name());
        m.put("errorMessage", r.getErrorMessage());
        m.put("createdAt", String.valueOf(r.getCreatedAt()));
        m.put("completedAt", r.getCompletedAt() == null ? null : r.getCompletedAt().toString());
        if (withPrompt) {
            m.put("prompt", r.getPrompt());
            m.put("expectedFlags", List.of(ExternalReturnFlag.values()).stream().map(Enum::name).toList());
        }
        return m;
    }
}

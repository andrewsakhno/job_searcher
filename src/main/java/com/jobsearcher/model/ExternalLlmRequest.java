package com.jobsearcher.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDateTime;

/**
 * One LLM request parked for an external model (see {@code ExternalLlmService}). The row keeps the
 * original request type and payload so the original handler can be replayed with the external
 * answer, plus the current prompt and every earlier step's response for multi-call handlers.
 */
@Entity
@Table(name = "external_llm_requests")
public class ExternalLlmRequest {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** {@code RateLimiterService.RequestType#name()} — a string so new request types need no migration. */
    @Column(name = "request_type", nullable = false)
    private String requestType;

    @Column(name = "job_id")
    private String jobId;

    /** The original queue payload (JSON map) the handler is replayed with. */
    @Column(name = "payload_json", columnDefinition = "TEXT")
    private String payloadJson;

    /** The prompt of the current step, including the JSON-envelope instruction. */
    @Column(name = "prompt", columnDefinition = "TEXT")
    private String prompt;

    /** 0-based index of the current LLM call within the handler. */
    @Column(name = "step_index", nullable = false)
    private int stepIndex;

    /** JSON array of the unwrapped answers of the steps already completed. */
    @Column(name = "responses_json", columnDefinition = "TEXT")
    private String responsesJson;

    /** The raw JSON envelope the external model last submitted. */
    @Column(name = "result_json", columnDefinition = "TEXT")
    private String resultJson;

    @Enumerated(EnumType.STRING)
    @Column(name = "return_flag")
    private ExternalReturnFlag returnFlag;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private ExternalLlmRequestStatus status = ExternalLlmRequestStatus.PENDING;

    @Enumerated(EnumType.STRING)
    @Column(name = "origin", nullable = false)
    private ExternalLlmOrigin origin;

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "claimed_at")
    private LocalDateTime claimedAt;

    @Column(name = "completed_at")
    private LocalDateTime completedAt;

    protected ExternalLlmRequest() {}

    public ExternalLlmRequest(String requestType, String jobId, String payloadJson, String prompt,
                              ExternalLlmOrigin origin) {
        this.requestType = requestType;
        this.jobId = jobId;
        this.payloadJson = payloadJson;
        this.prompt = prompt;
        this.origin = origin;
        this.createdAt = LocalDateTime.now();
    }

    public Long getId() { return id; }
    public String getRequestType() { return requestType; }
    public String getJobId() { return jobId; }
    public String getPayloadJson() { return payloadJson; }
    public String getPrompt() { return prompt; }
    public void setPrompt(String prompt) { this.prompt = prompt; }
    public int getStepIndex() { return stepIndex; }
    public void setStepIndex(int stepIndex) { this.stepIndex = stepIndex; }
    public String getResponsesJson() { return responsesJson; }
    public void setResponsesJson(String responsesJson) { this.responsesJson = responsesJson; }
    public String getResultJson() { return resultJson; }
    public void setResultJson(String resultJson) { this.resultJson = resultJson; }
    public ExternalReturnFlag getReturnFlag() { return returnFlag; }
    public void setReturnFlag(ExternalReturnFlag returnFlag) { this.returnFlag = returnFlag; }
    public ExternalLlmRequestStatus getStatus() { return status; }
    public void setStatus(ExternalLlmRequestStatus status) { this.status = status; }
    public ExternalLlmOrigin getOrigin() { return origin; }
    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public LocalDateTime getClaimedAt() { return claimedAt; }
    public void setClaimedAt(LocalDateTime claimedAt) { this.claimedAt = claimedAt; }
    public LocalDateTime getCompletedAt() { return completedAt; }
    public void setCompletedAt(LocalDateTime completedAt) { this.completedAt = completedAt; }
}

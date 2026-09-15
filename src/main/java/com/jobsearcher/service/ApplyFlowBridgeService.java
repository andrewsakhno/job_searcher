package com.jobsearcher.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.model.ApplyFlowCommand;
import com.jobsearcher.model.ApplyFlowCommandStatus;
import com.jobsearcher.repository.ApplyFlowCommandRepository;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * Durable bridge from an external MCP client's {@code apply_flow_*} tool calls (see {@code
 * com.jobsearcher.mcp.ExtensionMcpConfig}) to the Chrome extension's side panel — structural twin of
 * {@link ChatControlBridgeService}, routed by {@code tabId} instead of a LinkedIn thread id (see {@code
 * ApplyFlowCommand}'s javadoc for why that routing is simpler here: no URL-matching lookup, either the
 * side panel hands back a fresh tabId from {@code OPEN_VACANCY} or the caller already has one from a
 * prior call). Requires a connected side panel at dispatch time, same safety rule as chat control — an
 * external model must never be able to drive a real job application while the candidate isn't watching.
 */
@Service
public class ApplyFlowBridgeService {

    private final ApplyFlowCommandRepository repository;
    private final ObjectMapper objectMapper;
    private final List<SseEmitter> emitters = new CopyOnWriteArrayList<>();
    private final Map<Long, CompletableFuture<Map<String, Object>>> waiting = new ConcurrentHashMap<>();

    public ApplyFlowBridgeService(ApplyFlowCommandRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    public SseEmitter subscribe() {
        SseEmitter emitter = new SseEmitter(0L);
        emitters.add(emitter);
        emitter.onCompletion(() -> emitters.remove(emitter));
        emitter.onTimeout(() -> emitters.remove(emitter));
        emitter.onError(e -> emitters.remove(emitter));
        return emitter;
    }

    @Transactional
    public CompletableFuture<Map<String, Object>> dispatchAndWait(String type, Long tabId, Map<String, Object> payload, long timeoutSeconds) {
        ApplyFlowCommand command = repository.save(new ApplyFlowCommand(type, tabId, toJson(payload)));
        CompletableFuture<Map<String, Object>> future = new CompletableFuture<>();
        waiting.put(command.getId(), future);
        broadcastCommand(command, payload);
        return future.orTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .whenComplete((r, e) -> {
                    waiting.remove(command.getId());
                    if (e != null) markTimedOutIfStillPending(command.getId());
                });
    }

    @Transactional
    public void markTimedOutIfStillPending(Long id) {
        ApplyFlowCommand command = repository.findById(id).orElse(null);
        if (command != null && command.getStatus() == ApplyFlowCommandStatus.PENDING) {
            command.complete(ApplyFlowCommandStatus.ERROR, toJson(Map.of("error", "timed out waiting for the side panel to claim this command")));
        }
    }

    @Transactional(readOnly = true)
    public List<ApplyFlowCommand> pendingCatchup() {
        return repository.findByStatusOrderByCreatedAtAsc(ApplyFlowCommandStatus.PENDING);
    }

    public boolean claim(Long id) {
        return repository.claim(id) > 0;
    }

    @Transactional
    public boolean complete(Long id, Map<String, Object> result, boolean error) {
        ApplyFlowCommand command = repository.findById(id).orElse(null);
        if (command == null) return false;
        command.complete(error ? ApplyFlowCommandStatus.ERROR : ApplyFlowCommandStatus.DONE, toJson(result));
        CompletableFuture<Map<String, Object>> future = waiting.get(id);
        if (future != null) future.complete(result);
        return true;
    }

    private void broadcastCommand(ApplyFlowCommand command, Map<String, Object> payload) {
        Map<String, Object> event = new HashMap<>();
        event.put("id", command.getId());
        event.put("type", command.getType());
        event.put("tabId", command.getTabId());
        event.put("payload", payload);
        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(SseEmitter.event().name("command").data(event, MediaType.APPLICATION_JSON));
            } catch (IOException e) {
                emitters.remove(emitter);
            }
        }
    }

    private String toJson(Map<String, Object> value) {
        try {
            return objectMapper.writeValueAsString(value == null ? Map.of() : value);
        } catch (Exception e) {
            return "{}";
        }
    }
}

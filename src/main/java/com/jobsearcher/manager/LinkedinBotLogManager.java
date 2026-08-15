package com.jobsearcher.manager;

import com.jobsearcher.model.LinkedinBotLog;
import com.jobsearcher.repository.LinkedinBotLogRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** CRUD/state-transitions around {@link LinkedinBotLog} — see its Javadoc for the overall flow. */
@Component
public class LinkedinBotLogManager {

    private final LinkedinBotLogRepository repository;

    public LinkedinBotLogManager(LinkedinBotLogRepository repository) {
        this.repository = repository;
    }

    /** Called on every {@code LinkedinChatReplyService#runGenerate} completion, confident or not. */
    @Transactional
    public LinkedinBotLog create(Map<String, String> payload, String prompt, String llmResponse,
                                  String reply, boolean confident, String interpretation) {
        LinkedinBotLog entry = new LinkedinBotLog(
                payload.get("threadId"), payload.get("threadUrl"), payload.get("contactName"), payload.get("folder"),
                payload.get("instructions"), payload.get("candidateAnswer"), payload.getOrDefault("messages", "[]"),
                prompt, llmResponse, reply, confident, interpretation);
        return repository.save(entry);
    }

    /** Cross-references this log row with the {@code LinkedinReadyDraft} its confident result spawned. */
    @Transactional
    public void linkReadyDraft(Long botLogId, Long readyDraftId) {
        repository.findById(botLogId).ifPresent(entry -> {
            entry.setReadyDraftId(readyDraftId);
            repository.save(entry);
        });
    }

    /** The corresponding ready draft was actually sent (extension clicked LinkedIn's Send button) — closes the loop. */
    @Transactional
    public void markSentByReadyDraftId(Long readyDraftId, String sentText) {
        repository.findByReadyDraftId(readyDraftId).ifPresent(entry -> {
            entry.setSent(true);
            entry.setSentAt(LocalDateTime.now());
            entry.setSentText(sentText);
            repository.save(entry);
        });
    }

    @Transactional(readOnly = true)
    public List<LinkedinBotLog> findRecent(int limit) {
        return repository.findAllByOrderByInsertedAtDesc(PageRequest.of(0, Math.max(1, Math.min(limit, 500))));
    }
}

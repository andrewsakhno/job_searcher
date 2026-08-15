package com.jobsearcher.manager;

import com.jobsearcher.model.LinkedinChatMessage;
import com.jobsearcher.repository.LinkedinChatMessageRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

/**
 * Durable per-message transcript behind {@link com.jobsearcher.model.LinkedinManagedContact} — see
 * {@link LinkedinChatMessage} for how the extension's always-full-thread scrapes get turned into an
 * append-only log via {@link #appendNew}.
 */
@Component
public class LinkedinChatMessageManager {

    private final LinkedinChatMessageRepository repository;

    public LinkedinChatMessageManager(LinkedinChatMessageRepository repository) {
        this.repository = repository;
    }

    /** {@code messages} is the freshly scraped, oldest-first, full transcript for {@code threadId} — anything at or beyond the already-stored row count is new. Safe to call repeatedly with the same or a growing list. */
    @Transactional
    public int appendNew(String threadId, List<Map<String, String>> messages) {
        long existing = repository.countByThreadId(threadId);
        int appended = 0;
        for (int i = (int) existing; i < messages.size(); i++) {
            Map<String, String> m = messages.get(i);
            repository.save(new LinkedinChatMessage(threadId, i, m.getOrDefault("sender", ""), m.getOrDefault("text", "")));
            appended++;
        }
        return appended;
    }

    @Transactional(readOnly = true)
    public List<LinkedinChatMessage> findHistory(String threadId) {
        return repository.findByThreadIdOrderByPositionAsc(threadId);
    }

    /** Wipes the durable transcript for a thread — called when its {@link com.jobsearcher.model.LinkedinManagedContact} is deleted, see {@link LinkedinManagedContactManager#delete}. */
    @Transactional
    public void deleteHistory(String threadId) {
        repository.deleteByThreadId(threadId);
    }
}

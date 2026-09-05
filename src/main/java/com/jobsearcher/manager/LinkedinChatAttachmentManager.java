package com.jobsearcher.manager;

import com.jobsearcher.model.LinkedinChatAttachment;
import com.jobsearcher.repository.LinkedinChatAttachmentRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

/**
 * Durable store for files the extension downloaded from LinkedIn chat messages — see
 * {@link LinkedinChatAttachment} for why the bytes always arrive pre-fetched rather than this app ever
 * reaching out to LinkedIn's CDN itself.
 */
@Component
public class LinkedinChatAttachmentManager {

    private final LinkedinChatAttachmentRepository repository;

    public LinkedinChatAttachmentManager(LinkedinChatAttachmentRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public LinkedinChatAttachment save(String threadId, Long chatMessageId, String sourceUrl, String fileName,
                                        String contentType, byte[] data) {
        return repository.save(new LinkedinChatAttachment(threadId, chatMessageId, sourceUrl, fileName, contentType, data));
    }

    @Transactional(readOnly = true)
    public List<LinkedinChatAttachment> findByThreadId(String threadId) {
        return repository.findByThreadIdOrderByCreatedAtAsc(threadId);
    }

    @Transactional(readOnly = true)
    public List<LinkedinChatAttachment> findByChatMessageId(Long chatMessageId) {
        return repository.findByChatMessageId(chatMessageId);
    }

    @Transactional(readOnly = true)
    public Optional<LinkedinChatAttachment> findById(Long id) {
        return repository.findById(id);
    }

    /** Called alongside {@code LinkedinChatMessageManager#deleteHistory} when a managed contact is hard-deleted — see {@code ExtensionApiController#deleteManagedContact}. */
    @Transactional
    public void deleteByThreadId(String threadId) {
        repository.deleteByThreadId(threadId);
    }
}

package com.jobsearcher.repository;

import com.jobsearcher.model.LinkedinChatAttachment;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface LinkedinChatAttachmentRepository extends JpaRepository<LinkedinChatAttachment, Long> {

    List<LinkedinChatAttachment> findByThreadIdOrderByCreatedAtAsc(String threadId);

    List<LinkedinChatAttachment> findByChatMessageId(Long chatMessageId);

    void deleteByThreadId(String threadId);
}

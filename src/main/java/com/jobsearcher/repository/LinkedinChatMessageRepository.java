package com.jobsearcher.repository;

import com.jobsearcher.model.LinkedinChatMessage;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface LinkedinChatMessageRepository extends JpaRepository<LinkedinChatMessage, Long> {

    List<LinkedinChatMessage> findByThreadIdOrderByPositionAsc(String threadId);

    Optional<LinkedinChatMessage> findFirstByThreadIdAndStatusOrderByPositionDesc(String threadId, com.jobsearcher.model.LinkedinMessageStatus status);

    long countByThreadId(String threadId);

    void deleteByThreadId(String threadId);

    Optional<LinkedinChatMessage> findByThreadIdAndPosition(String threadId, int position);

    Optional<LinkedinChatMessage> findByReadyDraftId(Long readyDraftId);
}

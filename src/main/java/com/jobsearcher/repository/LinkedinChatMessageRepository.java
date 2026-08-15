package com.jobsearcher.repository;

import com.jobsearcher.model.LinkedinChatMessage;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface LinkedinChatMessageRepository extends JpaRepository<LinkedinChatMessage, Long> {

    List<LinkedinChatMessage> findByThreadIdOrderByPositionAsc(String threadId);

    long countByThreadId(String threadId);

    void deleteByThreadId(String threadId);
}

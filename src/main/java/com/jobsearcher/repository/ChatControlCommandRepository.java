package com.jobsearcher.repository;

import com.jobsearcher.model.ChatControlCommand;
import com.jobsearcher.model.ChatControlCommandStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface ChatControlCommandRepository extends JpaRepository<ChatControlCommand, Long> {

    List<ChatControlCommand> findByStatusOrderByCreatedAtAsc(ChatControlCommandStatus status);

    /**
     * Atomic claim: flips PENDING -> CLAIMED only if it's still PENDING, so two side panels (one per
     * browser window, both listening on the same SSE broadcast/catch-up list) can race to claim the
     * same command and only one ever wins — the other's 0-row update tells it to back off rather than
     * also executing the same send.
     */
    @Modifying
    @Query("update ChatControlCommand c set c.status = com.jobsearcher.model.ChatControlCommandStatus.CLAIMED "
            + "where c.id = :id and c.status = com.jobsearcher.model.ChatControlCommandStatus.PENDING")
    int claim(@Param("id") Long id);
}

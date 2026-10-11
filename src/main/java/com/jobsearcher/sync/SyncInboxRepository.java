package com.jobsearcher.sync;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface SyncInboxRepository extends JpaRepository<SyncInboxEntry, Long> {

    /** LIFO: the most recently received record decides which entity key is processed next. */
    Optional<SyncInboxEntry> findFirstByOrderBySeqDesc();

    List<SyncInboxEntry> findByEntityAndEntityKey(String entity, String entityKey);

    @Query("SELECT i.uuid FROM SyncInboxEntry i WHERE i.uuid IN :uuids")
    List<String> findExistingUuids(@Param("uuids") Collection<String> uuids);
}

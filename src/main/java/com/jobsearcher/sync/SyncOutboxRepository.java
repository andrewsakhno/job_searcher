package com.jobsearcher.sync;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

public interface SyncOutboxRepository extends JpaRepository<SyncOutboxEntry, Long> {

    List<SyncOutboxEntry> findByPeerOrderBySeqAsc(String peer, Pageable pageable);

    long countByPeer(String peer);

    /** The server's own (non-echo) undelivered records for one key, across peers. */
    List<SyncOutboxEntry> findByEntityAndEntityKeyAndOriginIsNull(String entity, String entityKey);

    List<SyncOutboxEntry> findByPeerAndEntityAndEntityKey(String peer, String entity, String entityKey);

    @Modifying
    @Query("DELETE FROM SyncOutboxEntry o WHERE o.peer = :peer AND o.uuid IN :uuids")
    int deleteAcked(@Param("peer") String peer, @Param("uuids") Collection<String> uuids);

    @Query("SELECT o.entityKey FROM SyncOutboxEntry o WHERE o.peer = :peer AND o.entity = :entity AND o.kind = 'FULL'")
    List<String> findPendingFullKeys(@Param("peer") String peer, @Param("entity") String entity);
}

package com.jobsearcher.sync;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

public interface SyncProcessedRepository extends JpaRepository<SyncProcessedId, String> {

    @Query("SELECT p.uuid FROM SyncProcessedId p WHERE p.uuid IN :uuids")
    List<String> findExistingUuids(@Param("uuids") Collection<String> uuids);

    @Modifying
    @Query("DELETE FROM SyncProcessedId p WHERE p.processedAt < :cutoff")
    int deleteOlderThan(@Param("cutoff") LocalDateTime cutoff);
}

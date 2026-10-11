package com.jobsearcher.sync;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.web.sync.ExchangeRequest;
import com.jobsearcher.web.sync.ExchangeResponse;
import com.jobsearcher.web.sync.ReconcileDto;
import com.jobsearcher.web.sync.SyncRecordDto;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Transport half of the sync: one round-trip moves records between the two outboxes and nothing
 * else. Received records are only stored (and acked); applying them is the offline
 * {@link SyncInboxProcessor}'s job, so a slow or failing apply never blocks the exchange.
 */
@Service
public class SyncExchangeService {

    /** Server records per response; the device keeps exchanging while {@code hasMore}. */
    static final int MAX_BATCH = 300;
    private static final int IN_CHUNK = 1000;

    private final SyncOutboxRepository outbox;
    private final SyncInboxRepository inbox;
    private final SyncProcessedRepository processed;
    private final SyncOutboxMaterializer materializer;
    private final ObjectMapper mapper = new ObjectMapper();

    public SyncExchangeService(SyncOutboxRepository outbox, SyncInboxRepository inbox,
                               SyncProcessedRepository processed, SyncOutboxMaterializer materializer) {
        this.outbox = outbox;
        this.inbox = inbox;
        this.processed = processed;
        this.materializer = materializer;
    }

    @Transactional
    public ExchangeResponse exchange(ExchangeRequest request) {
        String peer = request.getPeer();
        long now = System.currentTimeMillis();

        deleteAcked(peer, request.getAckedUuids());
        List<String> accepted = storeIncoming(peer, request.getRecords());

        for (ReconcileDto r : request.getReconcile()) {
            materializer.enqueueReconcile(peer, r.getEntity(), new HashSet<>(r.getHaveKeys()),
                    new HashSet<>(r.getStaleKeys()), r.getParams(), now);
        }
        materializer.materializeDirty(peer);

        List<SyncOutboxEntry> batch = outbox.findByPeerOrderBySeqAsc(peer, PageRequest.of(0, MAX_BATCH + 1));
        boolean hasMore = batch.size() > MAX_BATCH;
        if (hasMore) batch = batch.subList(0, MAX_BATCH);

        List<SyncRecordDto> records = new ArrayList<>(batch.size());
        for (SyncOutboxEntry e : batch) records.add(toDto(e));
        return new ExchangeResponse(now, accepted, records, hasMore, (int) inbox.count());
    }

    private void deleteAcked(String peer, List<String> uuids) {
        for (int i = 0; i < uuids.size(); i += IN_CHUNK) {
            outbox.deleteAcked(peer, uuids.subList(i, Math.min(uuids.size(), i + IN_CHUNK)));
        }
    }

    /** Stores unseen records and returns the uuid of EVERY received record: duplicates are acked too so the device can drop them. */
    private List<String> storeIncoming(String peer, List<SyncRecordDto> records) {
        List<String> accepted = new ArrayList<>(records.size());
        if (records.isEmpty()) return accepted;

        List<String> uuids = new ArrayList<>();
        for (SyncRecordDto r : records) if (r.getUuid() != null) uuids.add(r.getUuid());
        Set<String> known = new HashSet<>();
        for (int i = 0; i < uuids.size(); i += IN_CHUNK) {
            List<String> chunk = uuids.subList(i, Math.min(uuids.size(), i + IN_CHUNK));
            known.addAll(inbox.findExistingUuids(chunk));
            known.addAll(processed.findExistingUuids(chunk));
        }

        for (SyncRecordDto r : records) {
            if (r.getUuid() == null) continue;
            accepted.add(r.getUuid());
            if (known.contains(r.getUuid())) continue;
            SyncEntityAdapter adapter = materializer.adapter(r.getEntity());
            if (adapter == null || r.getKey() == null) continue;

            Map<String, Object> writable = new LinkedHashMap<>();
            for (Map.Entry<String, Object> f : r.getFields().entrySet()) {
                if (adapter.deviceWritableFields().contains(f.getKey())) writable.put(f.getKey(), f.getValue());
            }
            if (writable.isEmpty()) continue;

            SyncInboxEntry e = new SyncInboxEntry();
            e.setUuid(r.getUuid());
            e.setPeer(peer);
            e.setEntity(r.getEntity());
            e.setEntityKey(r.getKey());
            e.setKind(r.getKind() != null ? r.getKind() : SyncKind.PARTIAL);
            e.setTs(r.getTs());
            e.setPayload(writeJson(writable));
            inbox.save(e);
            known.add(r.getUuid());
        }
        return accepted;
    }

    private SyncRecordDto toDto(SyncOutboxEntry e) {
        SyncRecordDto dto = new SyncRecordDto();
        dto.setUuid(e.getUuid());
        dto.setEntity(e.getEntity());
        dto.setKey(e.getEntityKey());
        dto.setKind(e.getKind());
        dto.setTs(e.getTs());
        dto.setFields(readJson(e.getPayload()));
        return dto;
    }

    private String writeJson(Map<String, Object> value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot serialize sync payload", ex);
        }
    }

    private Map<String, Object> readJson(String json) {
        if (json == null || json.isBlank()) return new LinkedHashMap<>();
        try {
            return mapper.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot parse sync payload", ex);
        }
    }
}

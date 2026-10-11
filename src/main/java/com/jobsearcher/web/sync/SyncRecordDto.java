package com.jobsearcher.web.sync;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One unit of the outbox/inbox exchange: an entity key plus either a full snapshot, a partial set of
 * changed fields, or a delete marker. {@code ts} is epoch millis on the server's clock (the device
 * corrects its own stamps by the offset learned from {@link ExchangeResponse#getServerTime()}).
 */
public class SyncRecordDto {
    private String uuid;
    private String entity;
    private String key;
    private String kind;
    private long ts;
    private Map<String, Object> fields = new LinkedHashMap<>();

    public SyncRecordDto() {}

    public String getUuid() { return uuid; }
    public void setUuid(String uuid) { this.uuid = uuid; }
    public String getEntity() { return entity; }
    public void setEntity(String entity) { this.entity = entity; }
    public String getKey() { return key; }
    public void setKey(String key) { this.key = key; }
    public String getKind() { return kind; }
    public void setKind(String kind) { this.kind = kind; }
    public long getTs() { return ts; }
    public void setTs(long ts) { this.ts = ts; }
    public Map<String, Object> getFields() { return fields; }
    public void setFields(Map<String, Object> fields) { this.fields = fields != null ? fields : new LinkedHashMap<>(); }
}

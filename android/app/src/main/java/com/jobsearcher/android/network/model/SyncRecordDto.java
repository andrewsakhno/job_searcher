package com.jobsearcher.android.network.model;

import com.google.gson.JsonObject;

/** One outbox/inbox record on the wire — mirrors the webapp's {@code SyncRecordDto}. */
public class SyncRecordDto {
    public String uuid;
    public String entity;
    public String key;
    public String kind;
    /** Epoch millis on the webapp's clock. */
    public long ts;
    public JsonObject fields = new JsonObject();
}

package com.jobsearcher.web.sync;

import java.util.ArrayList;
import java.util.List;

/** Body of {@code POST /api/sync/exchange}: the device's outbox, acks for what it stored from the server, and an optional reconcile. */
public class ExchangeRequest {
    private String peer = "android";
    private List<String> ackedUuids = new ArrayList<>();
    private List<SyncRecordDto> records = new ArrayList<>();
    private List<ReconcileDto> reconcile = new ArrayList<>();

    public String getPeer() { return peer; }
    public void setPeer(String peer) { this.peer = peer != null && !peer.isBlank() ? peer : "android"; }
    public List<String> getAckedUuids() { return ackedUuids; }
    public void setAckedUuids(List<String> ackedUuids) { this.ackedUuids = ackedUuids != null ? ackedUuids : new ArrayList<>(); }
    public List<SyncRecordDto> getRecords() { return records; }
    public void setRecords(List<SyncRecordDto> records) { this.records = records != null ? records : new ArrayList<>(); }
    public List<ReconcileDto> getReconcile() { return reconcile; }
    public void setReconcile(List<ReconcileDto> reconcile) { this.reconcile = reconcile != null ? reconcile : new ArrayList<>(); }
}

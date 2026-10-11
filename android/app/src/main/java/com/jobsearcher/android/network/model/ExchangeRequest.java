package com.jobsearcher.android.network.model;

import java.util.ArrayList;
import java.util.List;

/** Body of {@code POST /api/sync/exchange}. */
public class ExchangeRequest {
    public String peer = "android";
    /** Uuids of server records already stored in the local inbox. */
    public List<String> ackedUuids = new ArrayList<>();
    public List<SyncRecordDto> records = new ArrayList<>();
    public List<ReconcileDto> reconcile = new ArrayList<>();
}

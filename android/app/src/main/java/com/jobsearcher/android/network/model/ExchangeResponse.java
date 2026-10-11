package com.jobsearcher.android.network.model;

import java.util.List;

/** Answer to {@link ExchangeRequest}. */
public class ExchangeResponse {
    public long serverTime;
    /** Uuids of our records the webapp stored — safe to drop from the local outbox. */
    public List<String> acceptedUuids;
    public List<SyncRecordDto> records;
    public boolean hasMore;
    public int serverPendingInbox;
}

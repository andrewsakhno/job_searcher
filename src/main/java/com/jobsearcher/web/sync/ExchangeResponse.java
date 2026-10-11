package com.jobsearcher.web.sync;

import java.util.List;

/** Answer to an {@link ExchangeRequest}: acks for the device's records, the next batch of server records, and the server clock for offset correction. */
public class ExchangeResponse {
    private long serverTime;
    private List<String> acceptedUuids;
    private List<SyncRecordDto> records;
    private boolean hasMore;
    private int serverPendingInbox;

    public ExchangeResponse(long serverTime, List<String> acceptedUuids, List<SyncRecordDto> records,
                            boolean hasMore, int serverPendingInbox) {
        this.serverTime = serverTime;
        this.acceptedUuids = acceptedUuids;
        this.records = records;
        this.hasMore = hasMore;
        this.serverPendingInbox = serverPendingInbox;
    }

    public long getServerTime() { return serverTime; }
    public List<String> getAcceptedUuids() { return acceptedUuids; }
    public List<SyncRecordDto> getRecords() { return records; }
    public boolean isHasMore() { return hasMore; }
    public int getServerPendingInbox() { return serverPendingInbox; }
}

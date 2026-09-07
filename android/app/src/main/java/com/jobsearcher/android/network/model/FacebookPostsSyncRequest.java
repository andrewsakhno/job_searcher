package com.jobsearcher.android.network.model;

import com.google.gson.annotations.SerializedName;
import java.util.List;

/** Body of the FB Groups tab's scoped {@code POST /api/sync/facebook-posts} pull-to-refresh — see {@code SyncManager#syncFacebookPostsOnly}. */
public class FacebookPostsSyncRequest {
    @SerializedName("deletions") public List<Long> deletions;
    @SerializedName("hidden")    public List<Long> hidden;
    @SerializedName("useful")    public List<Long> useful;
    /** The FB Groups tab's local "days back" filter — see {@code SyncPreferences#getFacebookPostsDaysFilter()}. */
    @SerializedName("days")      public Integer days;
}

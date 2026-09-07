package com.jobsearcher.web.sync;

import java.util.ArrayList;
import java.util.List;

/**
 * Body of the Android FB Groups tab's scoped {@code POST /api/sync/facebook-posts} pull-to-refresh
 * — a compact counterpart to the three {@code facebookPost*} lists on {@link SyncRequest}, kept as
 * its own class (rather than reusing {@link SyncRequest}) so this endpoint's body can't accidentally
 * carry unrelated pending state (vacancies/notes/filters/...) a full sync round-trip would also push.
 */
public class FacebookPostsSyncRequest {
    private List<Long> deletions = new ArrayList<>();
    private List<Long> hidden = new ArrayList<>();
    private List<Long> useful = new ArrayList<>();
    /** How many days back to fetch, from the FB Groups tab's local "days" filter — null falls back to {@code SyncService#DEFAULT_FACEBOOK_POSTS_SYNC_DAYS}. */
    private Integer days;

    public FacebookPostsSyncRequest() {}

    public List<Long> getDeletions() { return deletions; }
    public void setDeletions(List<Long> deletions) { this.deletions = deletions; }
    public List<Long> getHidden() { return hidden; }
    public void setHidden(List<Long> hidden) { this.hidden = hidden; }
    public List<Long> getUseful() { return useful; }
    public void setUseful(List<Long> useful) { this.useful = useful; }
    public Integer getDays() { return days; }
    public void setDays(Integer days) { this.days = days; }
}

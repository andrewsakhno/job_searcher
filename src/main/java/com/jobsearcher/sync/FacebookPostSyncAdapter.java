package com.jobsearcher.sync;

import com.jobsearcher.manager.FacebookPostManager;
import com.jobsearcher.model.FacebookPost;
import org.springframework.stereotype.Component;

import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Syncs {@code facebook_posts} as the {@code "facebook_post"} entity, keyed by the numeric id
 * (stringified). Posts the device must not show ({@code deleted}/{@code hidden}) are still
 * snapshotted with those flags set so the device drops its copy; a reconcile only lists the visible
 * ones.
 */
@Component
public class FacebookPostSyncAdapter implements SyncEntityAdapter {

    public static final String ENTITY = "facebook_post";

    /** Same fallback window the legacy snapshot used when the device sends no "days" filter. */
    private static final int DEFAULT_DAYS = 3;

    private static final Map<String, String> COLUMN_TO_FIELD = Map.ofEntries(
            Map.entry("group_name", "groupName"),
            Map.entry("group_url", "groupUrl"),
            Map.entry("author", "author"),
            Map.entry("author_url", "authorUrl"),
            Map.entry("text", "text"),
            Map.entry("post_url", "postUrl"),
            Map.entry("posted_at_text", "postedAtText"),
            Map.entry("scraped_at", "scrapedAt"),
            Map.entry("relevance_score", "relevanceScore"),
            Map.entry("useful", "useful"),
            Map.entry("deleted", "deleted"),
            Map.entry("hidden", "hidden"));

    private static final Set<String> ALL_FIELDS;
    static {
        Set<String> all = new java.util.HashSet<>(COLUMN_TO_FIELD.values());
        all.add("id");
        ALL_FIELDS = Set.copyOf(all);
    }

    private static final Set<String> DEVICE_WRITABLE = Set.of("deleted", "hidden", "useful");

    private final FacebookPostManager facebookPostManager;

    public FacebookPostSyncAdapter(FacebookPostManager facebookPostManager) {
        this.facebookPostManager = facebookPostManager;
    }

    @Override public String entity() { return ENTITY; }
    @Override public String table() { return "facebook_posts"; }
    @Override public String keyColumn() { return "id"; }
    @Override public Set<String> syncedColumns() { return COLUMN_TO_FIELD.keySet(); }
    @Override public Set<String> allFields() { return ALL_FIELDS; }
    @Override public Set<String> deviceWritableFields() { return DEVICE_WRITABLE; }

    @Override
    public Set<String> fieldsForColumn(String column) {
        String field = COLUMN_TO_FIELD.get(column);
        return field != null ? Set.of(field) : Set.of();
    }

    @Override
    public Optional<Map<String, Object>> snapshot(String key, Set<String> fields) {
        Long id = parseId(key);
        if (id == null) return Optional.empty();
        return facebookPostManager.findById(id).map(p -> restrict(toMap(p), fields));
    }

    @Override
    public List<String> visibleKeys(Map<String, String> params) {
        int days = parseDays(params.get("days"));
        return facebookPostManager.findRecent(days * 24).stream()
                .filter(p -> !p.isDeleted() && !p.isHidden())
                .map(p -> String.valueOf(p.getId()))
                .collect(Collectors.toList());
    }

    @Override
    public void applyIncoming(String key, Map<String, Object> fields) {
        Long id = parseId(key);
        if (id == null) return;
        if (Boolean.TRUE.equals(fields.get("deleted"))) facebookPostManager.markDeleted(id);
        if (Boolean.TRUE.equals(fields.get("hidden"))) facebookPostManager.markHidden(id);
        if (Boolean.TRUE.equals(fields.get("useful"))) facebookPostManager.markUseful(id);
    }

    private Map<String, Object> toMap(FacebookPost p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", p.getId());
        m.put("groupName", p.getGroupName());
        m.put("groupUrl", p.getGroupUrl());
        m.put("author", p.getAuthor());
        m.put("authorUrl", p.getAuthorUrl());
        m.put("text", p.getText());
        m.put("postUrl", p.getPostUrl());
        m.put("postedAtText", p.getPostedAtText());
        m.put("scrapedAt", p.getScrapedAt() != null ? p.getScrapedAt().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME) : null);
        m.put("relevanceScore", p.getRelevanceScore());
        m.put("useful", p.isUseful());
        m.put("deleted", p.isDeleted());
        m.put("hidden", p.isHidden());
        return m;
    }

    private Map<String, Object> restrict(Map<String, Object> full, Set<String> fields) {
        if (fields == null) return full;
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : full.entrySet()) {
            if (fields.contains(e.getKey()) || "id".equals(e.getKey())) out.put(e.getKey(), e.getValue());
        }
        return out;
    }

    private static Long parseId(String key) {
        try {
            return Long.parseLong(key);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int parseDays(String value) {
        try {
            int d = Integer.parseInt(value);
            return d > 0 ? d : DEFAULT_DAYS;
        } catch (NumberFormatException e) {
            return DEFAULT_DAYS;
        }
    }
}

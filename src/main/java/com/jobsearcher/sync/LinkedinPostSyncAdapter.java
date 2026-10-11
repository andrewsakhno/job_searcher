package com.jobsearcher.sync;

import com.jobsearcher.manager.LinkedinPostManager;
import com.jobsearcher.model.LinkedinPost;
import com.jobsearcher.model.LinkedinPostComment;
import org.springframework.stereotype.Component;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Syncs {@code linkedin_posts} as the {@code "linkedin_post"} entity (key = numeric id). The whole
 * comment tree rides inside the post record as a {@code comments} array, so a device never needs a
 * second entity: a tree replacement bumps {@code comments_synced_at}, which fires the change trigger.
 */
@Component
public class LinkedinPostSyncAdapter implements SyncEntityAdapter {

    public static final String ENTITY = "linkedin_post";

    private static final Map<String, String> COLUMN_TO_FIELD = Map.ofEntries(
            Map.entry("external_id", "externalId"),
            Map.entry("search_keywords", "searchKeywords"),
            Map.entry("author", "author"),
            Map.entry("author_url", "authorUrl"),
            Map.entry("author_headline", "authorHeadline"),
            Map.entry("text", "text"),
            Map.entry("post_url", "postUrl"),
            Map.entry("posted_at_text", "postedAtText"),
            Map.entry("reactions_count", "reactionsCount"),
            Map.entry("comments_count", "commentsCount"),
            Map.entry("scraped_at", "scrapedAt"),
            Map.entry("comments_synced_at", "comments"),
            Map.entry("deleted", "deleted"));

    private static final Set<String> ALL_FIELDS;
    static {
        Set<String> all = new HashSet<>(COLUMN_TO_FIELD.values());
        all.add("id");
        ALL_FIELDS = Set.copyOf(all);
    }

    private static final Set<String> DEVICE_WRITABLE = Set.of("deleted");

    private final LinkedinPostManager manager;

    public LinkedinPostSyncAdapter(LinkedinPostManager manager) {
        this.manager = manager;
    }

    @Override public String entity() { return ENTITY; }
    @Override public String table() { return "linkedin_posts"; }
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
        return manager.findById(id).map(p -> restrict(toMap(p, manager.commentsOf(id)), fields));
    }

    @Override
    public Map<String, Map<String, Object>> snapshots(Collection<String> keys) {
        List<Long> ids = keys.stream().map(LinkedinPostSyncAdapter::parseId).filter(java.util.Objects::nonNull).toList();
        Map<Long, List<LinkedinPostComment>> commentsByPost = manager.commentsOf(ids).stream()
                .collect(Collectors.groupingBy(LinkedinPostComment::getPostId, LinkedHashMap::new, Collectors.toList()));
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        for (Long id : ids) {
            manager.findById(id).ifPresent(p -> result.put(String.valueOf(id),
                    toMap(p, commentsByPost.getOrDefault(id, List.of()))));
        }
        return result;
    }

    @Override
    public List<String> visibleKeys(Map<String, String> params) {
        return manager.findVisible().stream().map(p -> String.valueOf(p.getId())).collect(Collectors.toList());
    }

    @Override
    public void applyIncoming(String key, Map<String, Object> fields) {
        Long id = parseId(key);
        if (id != null && Boolean.TRUE.equals(fields.get("deleted"))) manager.markDeleted(id);
    }

    private Map<String, Object> toMap(LinkedinPost p, List<LinkedinPostComment> comments) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", p.getId());
        m.put("externalId", p.getExternalId());
        m.put("searchKeywords", p.getSearchKeywords());
        m.put("author", p.getAuthor());
        m.put("authorUrl", p.getAuthorUrl());
        m.put("authorHeadline", p.getAuthorHeadline());
        m.put("text", p.getText());
        m.put("postUrl", p.getPostUrl());
        m.put("postedAtText", p.getPostedAtText());
        m.put("reactionsCount", p.getReactionsCount());
        m.put("commentsCount", p.getCommentsCount());
        m.put("scrapedAt", p.getScrapedAt() != null ? p.getScrapedAt().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME) : null);
        m.put("deleted", p.isDeleted());
        List<Map<String, Object>> tree = new ArrayList<>();
        for (LinkedinPostComment c : comments) {
            Map<String, Object> cm = new LinkedHashMap<>();
            cm.put("id", c.getExternalId());
            cm.put("parentId", c.getParentExternalId());
            cm.put("author", c.getAuthor());
            cm.put("authorUrl", c.getAuthorUrl());
            cm.put("authorHeadline", c.getAuthorHeadline());
            cm.put("text", c.getText());
            cm.put("postedAtText", c.getPostedAtText());
            cm.put("likes", c.getLikesCount());
            tree.add(cm);
        }
        m.put("comments", tree);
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
}

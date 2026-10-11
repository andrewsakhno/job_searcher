package com.jobsearcher.service;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Short-lived in-memory holding area for posts the extension scraped but nobody has asked to persist
 * yet. {@code linkedin_save_posts} references posts by urn instead of the LLM echoing whole post
 * bodies back, which would cost tokens and risk corrupting the text. Bounded, oldest-evicted; lost on
 * restart by design (a save is an explicit follow-up to a search in the same session).
 */
@Component
public class LinkedinPostScrapeCache {

    private static final int MAX_ENTRIES = 500;

    private final Map<String, Entry> entries = new LinkedHashMap<>(16, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Entry> eldest) {
            return size() > MAX_ENTRIES;
        }
    };

    public record Entry(Map<String, Object> post, String searchKeywords) {}

    /** Stores a post; a detail scrape (with comments) replaces a card-only one, never the other way round. */
    public synchronized void put(Map<String, Object> post, String searchKeywords) {
        Object urn = post.get("urn");
        if (urn == null) return;
        String key = String.valueOf(urn);
        Entry existing = entries.get(key);
        boolean incomingHasComments = post.get("comments") instanceof List<?>;
        if (existing != null && existing.post().get("comments") instanceof List<?> && !incomingHasComments) {
            Map<String, Object> merged = new LinkedHashMap<>(post);
            merged.put("comments", existing.post().get("comments"));
            post = merged;
        }
        entries.remove(key);
        entries.put(key, new Entry(post, searchKeywords != null ? searchKeywords
                : existing != null ? existing.searchKeywords() : null));
    }

    public synchronized Optional<Entry> get(String urn) {
        return Optional.ofNullable(entries.get(urn));
    }

    /** Posts from the most recent search (same keywords as the newest entry), in the order that search returned them. */
    public synchronized List<Entry> lastSearch() {
        List<Entry> all = new ArrayList<>(entries.values());
        List<Entry> list = new ArrayList<>();
        if (all.isEmpty()) return list;
        String keywords = all.get(all.size() - 1).searchKeywords();
        for (Entry e : all) {
            if (keywords == null ? e.searchKeywords() == null : keywords.equals(e.searchKeywords())) list.add(e);
        }
        return list;
    }
}

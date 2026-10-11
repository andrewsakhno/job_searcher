package com.jobsearcher.android.ui.posts;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Turns the flat comment array stored on a post (each comment pointing at its parent through
 * {@code parentId}) into a depth-first list ready for a RecyclerView: every node carries its depth, so
 * replies render indented under their parent in on-page order.
 */
final class LinkedinCommentTree {

    /** Guards against pathological nesting and parent cycles in scraped data. */
    private static final int MAX_DEPTH = 8;

    static final class Node {
        final String id;
        final String author;
        final String authorHeadline;
        final String text;
        final String postedAtText;
        final Integer likes;
        final int depth;

        Node(String id, String author, String authorHeadline, String text, String postedAtText, Integer likes, int depth) {
            this.id = id;
            this.author = author;
            this.authorHeadline = authorHeadline;
            this.text = text;
            this.postedAtText = postedAtText;
            this.likes = likes;
            this.depth = depth;
        }
    }

    private LinkedinCommentTree() {}

    static List<Node> flatten(String commentsJson) {
        List<JsonObject> all = parse(commentsJson);
        Set<String> knownIds = new HashSet<>();
        for (JsonObject c : all) {
            String id = str(c, "id");
            if (id != null) knownIds.add(id);
        }
        Map<String, List<JsonObject>> children = new HashMap<>();
        List<JsonObject> roots = new ArrayList<>();
        for (JsonObject c : all) {
            String parent = str(c, "parentId");
            // A reply whose parent was not scraped is shown at the top level rather than lost.
            if (parent == null || !knownIds.contains(parent)) roots.add(c);
            else children.computeIfAbsent(parent, k -> new ArrayList<>()).add(c);
        }
        List<Node> out = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        for (JsonObject root : roots) append(root, 0, children, out, visited);
        return out;
    }

    private static void append(JsonObject c, int depth, Map<String, List<JsonObject>> children,
                               List<Node> out, Set<String> visited) {
        String id = str(c, "id");
        if (id != null && !visited.add(id)) return;
        out.add(new Node(id, str(c, "author"), str(c, "authorHeadline"), str(c, "text"),
            str(c, "postedAtText"), integer(c, "likes"), Math.min(depth, MAX_DEPTH)));
        List<JsonObject> kids = id != null ? children.get(id) : null;
        if (kids == null) return;
        for (JsonObject kid : kids) append(kid, depth + 1, children, out, visited);
    }

    private static List<JsonObject> parse(String json) {
        List<JsonObject> out = new ArrayList<>();
        if (json == null || json.isEmpty()) return out;
        try {
            JsonElement root = JsonParser.parseString(json);
            if (!root.isJsonArray()) return out;
            JsonArray array = root.getAsJsonArray();
            for (JsonElement e : array) if (e.isJsonObject()) out.add(e.getAsJsonObject());
        } catch (RuntimeException ignored) {
            // malformed payload: show the post without comments
        }
        return out;
    }

    private static String str(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e == null || e.isJsonNull() ? null : e.getAsString();
    }

    private static Integer integer(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e == null || e.isJsonNull() ? null : e.getAsInt();
    }
}

package com.jobsearcher.service;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Multi-pattern substring matcher. {@code VacancySpecService} needs to know whether a vacancy
 * title contains ANY of up to a few thousand accumulated exclude-title patterns; checking every
 * pattern against every title with {@code String.contains()} is O(rows * patterns) — the exact
 * bottleneck the Android app's own copy of this class (see {@code android/.../ui/vacancies/AhoCorasick.java})
 * was written to eliminate after it caused a main-thread ANR there at 20k vacancies x 2.4k patterns.
 * Building this automaton once per filter set and walking each title through it in a single pass is
 * O(patterns) to build plus O(title length) per lookup, independent of pattern count.
 */
final class AhoCorasick {

    private static final class Node {
        final Map<Character, Node> children = new HashMap<>();
        Node fail;
        boolean terminal;
    }

    private final Node root = new Node();
    private final boolean empty;

    private AhoCorasick(List<String> patterns) {
        boolean any = false;
        for (String p : patterns) {
            if (p == null || p.isEmpty()) continue;
            any = true;
            Node node = root;
            for (int i = 0; i < p.length(); i++) {
                node = node.children.computeIfAbsent(p.charAt(i), c -> new Node());
            }
            node.terminal = true;
        }
        this.empty = !any;
        if (!empty) buildFailLinks();
    }

    static AhoCorasick build(List<String> patterns) {
        return new AhoCorasick(patterns);
    }

    private void buildFailLinks() {
        root.fail = root;
        ArrayDeque<Node> queue = new ArrayDeque<>();
        for (Node child : root.children.values()) {
            child.fail = root;
            queue.add(child);
        }
        while (!queue.isEmpty()) {
            Node node = queue.poll();
            for (Map.Entry<Character, Node> entry : node.children.entrySet()) {
                char c = entry.getKey();
                Node child = entry.getValue();
                Node f = node.fail;
                while (f != root && f.children.get(c) == null) f = f.fail;
                Node target = f.children.get(c);
                child.fail = (target != null && target != child) ? target : root;
                child.terminal |= child.fail.terminal;
                queue.add(child);
            }
        }
    }

    /** True if the haystack contains any of the built patterns as a substring. */
    boolean matchesAny(String haystack) {
        if (empty || haystack == null || haystack.isEmpty()) return false;
        Node node = root;
        for (int i = 0; i < haystack.length(); i++) {
            char c = haystack.charAt(i);
            while (node != root && node.children.get(c) == null) node = node.fail;
            Node next = node.children.get(c);
            node = (next != null) ? next : root;
            if (node.terminal) return true;
        }
        return false;
    }
}

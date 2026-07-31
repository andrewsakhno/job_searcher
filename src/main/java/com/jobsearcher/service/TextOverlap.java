package com.jobsearcher.service;

import java.util.HashSet;
import java.util.Set;

/**
 * Crude bag-of-words overlap between two free-text strings, shared by the two places that need the
 * <em>same</em> notion of "these two texts are talking about the same thing":
 * {@code CvMatchService.groundedOnly} (is this LLM-produced bullet actually grounded in the vacancy
 * description, or hallucinated from the CV?) and
 * {@code KnowledgeBankManager#suggestProjectForSkill} (which knowledge-bank entry most plausibly
 * covers this required skill?).
 *
 * <p>Deliberately dumb — lowercase, split on non-alphanumerics, drop words shorter than 4 chars and
 * a small stopword list, compare as sets. No stemming, no synonyms, no scoring model. Both call
 * sites are tolerant of imprecision: one only drops entries with <em>zero</em> overlap, the other
 * only prefills a UI field. Sharing it keeps those two heuristics from silently drifting apart.
 */
public final class TextOverlap {

    private static final Set<String> STOPWORDS = Set.of(
        "with", "that", "this", "from", "have", "will", "your", "their", "into", "such",
        "about", "which", "these", "those", "than", "then", "also", "some", "more", "most");

    private TextOverlap() {}

    /** Significant lowercase words of {@code text} (length >= 4, not a stopword); empty set for null. */
    public static Set<String> normalizeWords(String text) {
        if (text == null) return Set.of();
        Set<String> words = new HashSet<>();
        for (String w : text.toLowerCase().split("[^a-z0-9]+")) {
            if (w.length() >= 4 && !STOPWORDS.contains(w)) words.add(w);
        }
        return words;
    }

    /** {@code true} if the two texts share at least one significant word. */
    public static boolean overlaps(String a, String b) {
        return overlaps(a, normalizeWords(b));
    }

    /**
     * As {@link #overlaps(String, String)}, but against an already-normalized word set — for callers
     * that compare many candidates against one fixed reference text (e.g. one vacancy description).
     */
    public static boolean overlaps(String a, Set<String> normalizedB) {
        return normalizeWords(a).stream().anyMatch(normalizedB::contains);
    }

    /** How many significant words the two texts share — 0 means no overlap at all. */
    public static int overlapCount(String a, String b) {
        Set<String> wordsB = normalizeWords(b);
        int count = 0;
        for (String w : normalizeWords(a)) {
            if (wordsB.contains(w)) count++;
        }
        return count;
    }
}

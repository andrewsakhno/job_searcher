package com.jobsearcher.service;

import java.util.HashSet;
import java.util.Set;

/**
 * Crude bag-of-words overlap between two free-text strings, shared by the places that need the
 * <em>same</em> notion of "these two texts are talking about the same thing":
 * {@code CvMatchService.isGrounded} (is this LLM-produced bullet actually grounded in the vacancy
 * description, or hallucinated from the CV?) and
 * {@code KnowledgeBankManager#suggestProjectForSkill} (which knowledge-bank entry most plausibly
 * covers this required skill?).
 *
 * <p>Deliberately dumb — lowercase, split on non-alphanumerics, drop words shorter than 4 chars and
 * a small stopword list, compare as sets. No stemming, no synonyms, no scoring model. Both call
 * sites are tolerant of imprecision — {@code suggestProjectForSkill} only prefills a UI field, and
 * {@code isGrounded} requires more than one incidental shared word before trusting a multi-word
 * entry (see its own javadoc) — sharing this primitive just keeps those two heuristics from silently
 * drifting apart on what counts as "overlap" in the first place.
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

package com.jobsearcher.manager;

import com.jobsearcher.model.FacebookPost;
import com.jobsearcher.repository.FacebookPostRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Storage-only ingestion of Facebook group posts scraped by {@code chrome-extension/content.js#scrapeFacebookPosts}
 * — see {@link FacebookPost} for why dedup keys off {@code externalPostId} rather than a synthetic id.
 * Relevance scoring itself lives in {@code FacebookPostRelevanceService}; this class only persists the
 * finished verdict, same split as {@link #saveSummary}/{@code FacebookPostSummaryService}.
 */
@Component
public class FacebookPostManager {

    /** Backs the {@code /fbgroups} page's "За последние, ч" input as a persisted default (see {@code FacebookGroupsController}) — also read by the Chrome extension ({@code GET /api/extension/facebook/max-age-hours}) so its scraping only keeps/ingests posts within the same window instead of everything found on the page. */
    public static final String MAX_AGE_HOURS_KEY = "facebook_scrape_max_age_hours";
    public static final int DEFAULT_MAX_AGE_HOURS = 24;

    /** Backs the {@code /fbgroups} page's relevance on/off filter toggle and its numeric threshold as persisted defaults (see {@code FacebookGroupsController}). */
    public static final String RELEVANCE_FILTER_ENABLED_KEY = "facebook_relevance_filter_enabled";
    public static final String RELEVANCE_FILTER_MIN_SCORE_KEY = "facebook_relevance_filter_min_score";
    public static final boolean DEFAULT_RELEVANCE_FILTER_ENABLED = false;
    public static final int DEFAULT_RELEVANCE_FILTER_MIN_SCORE = 50;

    private final FacebookPostRepository repository;

    public FacebookPostManager(FacebookPostRepository repository) {
        this.repository = repository;
    }

    /** {@code newPostIds} lets callers (see {@code ExtensionApiController}) kick off per-post background work — e.g. relevance auto-analysis — for exactly the posts that are actually new. */
    public record IngestResult(int ingested, int skipped, List<Long> newPostIds) {}

    /** Saves every post whose {@code externalPostId} isn't already stored; everything else is counted as skipped (already seen). */
    @Transactional
    public IngestResult ingest(List<Map<String, String>> posts) {
        int skipped = 0;
        List<Long> newPostIds = new ArrayList<>();
        for (Map<String, String> p : posts) {
            String externalPostId = p.get("externalPostId");
            if (externalPostId == null || externalPostId.isBlank() || repository.existsByExternalPostId(externalPostId)) {
                skipped++;
                continue;
            }
            FacebookPost saved = repository.save(new FacebookPost(externalPostId, p.get("groupName"), p.get("groupUrl"),
                    p.get("author"), p.get("authorUrl"), p.getOrDefault("text", ""), p.get("postUrl"), p.get("postedAtText")));
            newPostIds.add(saved.getId());
        }
        return new IngestResult(newPostIds.size(), skipped, newPostIds);
    }

    @Transactional(readOnly = true)
    public List<FacebookPost> findRecent(int hours) {
        return repository.findByScrapedAtAfterOrderByScrapedAtDesc(LocalDateTime.now().minusHours(hours));
    }

    @Transactional(readOnly = true)
    public Page<FacebookPost> findPage(Specification<FacebookPost> spec, Pageable pageable) {
        return repository.findAll(spec, pageable);
    }

    @Transactional(readOnly = true)
    public List<String> findDistinctGroups(int hours) {
        return repository.findDistinctGroupNames(LocalDateTime.now().minusHours(hours));
    }

    @Transactional(readOnly = true)
    public List<String> findDistinctAuthors(int hours) {
        return repository.findDistinctAuthors(LocalDateTime.now().minusHours(hours));
    }

    /** Persists the Russian translation of a post's {@link FacebookPost#getText()} into {@code translated_text} — the "Текст" column then displays it in place of the original, see {@code fbgroups.js}. Also clears {@link FacebookPost#getTranslateTaskId()}, since a finished translation is no longer pending. */
    @Transactional
    public void saveTranslation(Long id, String translatedText) {
        repository.findById(id).ifPresent(post -> {
            post.setTranslatedText(translatedText);
            post.setTranslateTaskId(null);
            post.setTranslateTaskStartedAt(null);
            repository.save(post);
        });
    }

    @Transactional(readOnly = true)
    public Optional<FacebookPost> findById(Long id) {
        return repository.findById(id);
    }

    /** Ids of every non-deleted, non-cleared, text-bearing post still missing a summary — see {@code FacebookPostSummaryService#enqueueAllEligible}. */
    @Transactional(readOnly = true)
    public List<Long> findIdsMissingSummary() {
        return repository.findIdsMissingSummary();
    }

    /** Ids of every non-deleted, non-cleared, text-bearing post still missing a relevance score — see {@code FacebookPostRelevanceService#enqueueAllEligible}. */
    @Transactional(readOnly = true)
    public List<Long> findIdsMissingRelevance() {
        return repository.findIdsMissingRelevance();
    }

    /** Marks a post as having a translate request in flight — see {@link FacebookPost#getTranslateTaskId()}. */
    @Transactional
    public void startTranslateTask(Long id, String taskId) {
        repository.findById(id).ifPresent(post -> {
            post.setTranslateTaskId(taskId);
            post.setTranslateTaskStartedAt(LocalDateTime.now());
            repository.save(post);
        });
    }

    /** Clears a pending translate marker without touching {@code translated_text} — used when the request finally failed, see {@code TranslateController}. */
    @Transactional
    public void clearTranslateTask(Long id) {
        repository.findById(id).ifPresent(post -> {
            post.setTranslateTaskId(null);
            post.setTranslateTaskStartedAt(null);
            repository.save(post);
        });
    }

    /** Soft-deletes a post — see {@link FacebookPost#isDeleted()}. */
    @Transactional
    public boolean markDeleted(Long id) {
        return repository.findById(id).map(post -> {
            post.setDeleted(true);
            repository.save(post);
            return true;
        }).orElse(false);
    }

    /** Persists the LLM-generated gist into {@code summary_text} once {@code FacebookPostSummaryService} finishes computing it. */
    @Transactional
    public void saveSummary(Long id, String summaryText) {
        repository.findById(id).ifPresent(post -> {
            post.setSummaryText(summaryText);
            repository.save(post);
        });
    }

    /**
     * Clears a post's summary — the "×" on the summary panel, letting it be regenerated from scratch.
     * Also flags {@link FacebookPost#isSummaryCleared()} so the background auto-summarize triggered
     * on ingest ({@code FacebookPostSummaryService#enqueueIfEligible}) leaves this post alone until
     * the user re-triggers it explicitly via the icon.
     */
    @Transactional
    public void clearSummary(Long id) {
        repository.findById(id).ifPresent(post -> {
            post.setSummaryText(null);
            post.setSummaryCleared(true);
            repository.save(post);
        });
    }

    /** Persists the 0-100 relevance verdict + reason into {@code relevance_score}/{@code relevance_reason} once {@code FacebookPostRelevanceService} finishes computing it. */
    @Transactional
    public void saveRelevance(Long id, Integer score, String reason) {
        repository.findById(id).ifPresent(post -> {
            post.setRelevanceScore(score);
            post.setRelevanceReason(reason);
            repository.save(post);
        });
    }

    /**
     * Clears a post's relevance verdict — the "×" on the relevance badge, letting it be regenerated
     * from scratch. Also flags {@link FacebookPost#isRelevanceCleared()} so the background
     * auto-analysis triggered on ingest ({@code FacebookPostRelevanceService#enqueueIfEligible})
     * leaves this post alone until the user re-triggers analysis explicitly via the icon.
     */
    @Transactional
    public void clearRelevance(Long id) {
        repository.findById(id).ifPresent(post -> {
            post.setRelevanceScore(null);
            post.setRelevanceReason(null);
            post.setRelevanceCleared(true);
            repository.save(post);
        });
    }

    /** Android FB Groups pill's "Скрыть" button — excludes the post from every relevance computation (see {@link FacebookPost#isHidden()}) without soft-deleting it on the webapp's own {@code /fbgroups} page. */
    @Transactional
    public void markHidden(Long id) {
        repository.findById(id).ifPresent(post -> {
            post.setHidden(true);
            repository.save(post);
        });
    }

    /** Android FB Groups pill's "Полезно" button — flags the post as a positive relevance signal and pins {@link FacebookPost#getRelevanceScore()} to 100 (see {@link FacebookPost#isUseful()}). */
    @Transactional
    public void markUseful(Long id) {
        repository.findById(id).ifPresent(post -> {
            post.setUseful(true);
            post.setRelevanceScore(100);
            post.setRelevanceReason("Отмечено как полезное пользователем");
            repository.save(post);
        });
    }
}

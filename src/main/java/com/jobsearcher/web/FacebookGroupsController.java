package com.jobsearcher.web;

import com.jobsearcher.manager.FacebookPostManager;
import com.jobsearcher.manager.FacebookTopicTagManager;
import com.jobsearcher.manager.FilterStateManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.model.FacebookPost;
import com.jobsearcher.model.FacebookTopicTag;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.service.FacebookPostRelevanceService;
import com.jobsearcher.service.FacebookPostSpecService;
import com.jobsearcher.service.FacebookPostSummaryService;
import com.jobsearcher.service.FacebookTopicTagEmbeddingService;
import com.jobsearcher.service.RateLimiterService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The "FB Groups" page — raw posts collected by {@code chrome-extension/content.js#scrapeFacebookPosts}
 * via the side panel's "Facebook Groups" panel, see {@link FacebookPostManager}. Structural twin of
 * {@link VacanciesController}: infinite-scroll pagination plus DB-backed Group/Author column filters
 * (click a pill to include/exclude, same mechanism as vacancies' Company/Location columns).
 */
@Controller
public class FacebookGroupsController {

    private static final int PAGE_SIZE = 20;
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");

    /** A pending {@code translateTaskId} older than this is treated as orphaned (e.g. its queue row was dropped on a restart, see {@code RateLimiterService#rehydrateOnStartup}) and re-triggerable instead of leaving the button disabled forever — see {@link #translatePost}. Generous on purpose: a slow local Ollama model can legitimately take several minutes. */
    private static final Duration STALE_TRANSLATE_TASK_AGE = Duration.ofMinutes(30);

    private final FacebookPostManager facebookPostManager;
    private final FacebookPostSpecService specService;
    private final FilterStateManager filterStateManager;
    private final TranslateController translateController;
    private final FacebookPostSummaryService summaryService;
    private final FacebookPostRelevanceService relevanceService;
    private final FacebookTopicTagManager topicTagManager;
    private final FacebookTopicTagEmbeddingService topicTagEmbeddingService;
    private final JsPropertyManager jsPropertyManager;
    private final RateLimiterService rateLimiterService;

    public FacebookGroupsController(FacebookPostManager facebookPostManager,
                                    FacebookPostSpecService specService,
                                    FilterStateManager filterStateManager,
                                    TranslateController translateController,
                                    FacebookPostSummaryService summaryService,
                                    FacebookPostRelevanceService relevanceService,
                                    FacebookTopicTagManager topicTagManager,
                                    FacebookTopicTagEmbeddingService topicTagEmbeddingService,
                                    JsPropertyManager jsPropertyManager,
                                    RateLimiterService rateLimiterService) {
        this.facebookPostManager = facebookPostManager;
        this.specService = specService;
        this.filterStateManager = filterStateManager;
        this.translateController = translateController;
        this.summaryService = summaryService;
        this.relevanceService = relevanceService;
        this.topicTagManager = topicTagManager;
        this.topicTagEmbeddingService = topicTagEmbeddingService;
        this.jsPropertyManager = jsPropertyManager;
        this.rateLimiterService = rateLimiterService;
    }

    /** Resolves the "За последние, ч" window: an explicit {@code hours} param wins (and, from the main page load, becomes the new persisted default so the Chrome extension's scraping stays in sync, see {@link FacebookPostManager#MAX_AGE_HOURS_KEY}); otherwise falls back to whatever was last persisted, or {@link FacebookPostManager#DEFAULT_MAX_AGE_HOURS}. */
    private int resolveHours(Integer hours, boolean persist) {
        if (hours != null) {
            if (persist) {
                jsPropertyManager.save(new JsProperty(FacebookPostManager.MAX_AGE_HOURS_KEY, String.valueOf(hours)));
            }
            return hours;
        }
        return jsPropertyManager.findById(FacebookPostManager.MAX_AGE_HOURS_KEY)
                .map(JsProperty::getValue).map(Integer::parseInt).orElse(FacebookPostManager.DEFAULT_MAX_AGE_HOURS);
    }

    /** Resolves the relevance filter's on/off toggle and its numeric threshold — same "explicit param wins and persists, else fall back to last-persisted default" idiom as {@link #resolveHours}. */
    private boolean resolveRelevanceFilterEnabled(Boolean relevanceFilterEnabled, boolean persist) {
        if (relevanceFilterEnabled != null) {
            if (persist) {
                jsPropertyManager.save(new JsProperty(FacebookPostManager.RELEVANCE_FILTER_ENABLED_KEY, String.valueOf(relevanceFilterEnabled)));
            }
            return relevanceFilterEnabled;
        }
        return jsPropertyManager.findById(FacebookPostManager.RELEVANCE_FILTER_ENABLED_KEY)
                .map(JsProperty::getValue).map(Boolean::parseBoolean).orElse(FacebookPostManager.DEFAULT_RELEVANCE_FILTER_ENABLED);
    }

    private int resolveRelevanceFilterMinScore(Integer relevanceFilterMinScore, boolean persist) {
        if (relevanceFilterMinScore != null) {
            if (persist) {
                jsPropertyManager.save(new JsProperty(FacebookPostManager.RELEVANCE_FILTER_MIN_SCORE_KEY, String.valueOf(relevanceFilterMinScore)));
            }
            return relevanceFilterMinScore;
        }
        return jsPropertyManager.findById(FacebookPostManager.RELEVANCE_FILTER_MIN_SCORE_KEY)
                .map(JsProperty::getValue).map(Integer::parseInt).orElse(FacebookPostManager.DEFAULT_RELEVANCE_FILTER_MIN_SCORE);
    }

    private record ResolvedSpec(Specification<FacebookPost> spec, Sort sort,
                                 List<String> preferredGroups, List<String> preferredAuthors,
                                 Map<String, Boolean> groupsPreferredMap, Map<String, Boolean> authorsPreferredMap) {}

    private ResolvedSpec buildSpec(int hours, boolean showDeleted, boolean relevanceFilterEnabled, int relevanceFilterMinScore) {
        Map<String, Boolean> groupsPreferredMap = filterStateManager.findPreferredMap("fbGroups");
        Map<String, Boolean> authorsPreferredMap = filterStateManager.findPreferredMap("fbAuthors");

        List<String> preferredGroups = new ArrayList<>();
        List<String> excludedGroups = new ArrayList<>();
        groupsPreferredMap.forEach((value, preferred) -> (preferred ? preferredGroups : excludedGroups).add(value));

        List<String> preferredAuthors = new ArrayList<>();
        List<String> excludedAuthors = new ArrayList<>();
        authorsPreferredMap.forEach((value, preferred) -> (preferred ? preferredAuthors : excludedAuthors).add(value));

        Sort sort = (preferredGroups.isEmpty() && preferredAuthors.isEmpty())
                ? Sort.by("scrapedAt").descending() : Sort.unsorted();
        Specification<FacebookPost> spec = specService.build(hours, excludedGroups, excludedAuthors, showDeleted, relevanceFilterEnabled, relevanceFilterMinScore)
                .and(specService.buildPreferredBoost(preferredGroups, preferredAuthors));
        return new ResolvedSpec(spec, sort, preferredGroups, preferredAuthors, groupsPreferredMap, authorsPreferredMap);
    }

    @GetMapping("/fbgroups")
    public String fbGroups(@RequestParam(required = false) Integer hours,
                           @RequestParam(defaultValue = "0") int page,
                           @RequestParam(defaultValue = "false") boolean showDeleted,
                           @RequestParam(required = false) Boolean relevanceFilterEnabled,
                           @RequestParam(required = false) Integer relevanceFilterMinScore,
                           Model model) {
        int resolvedHours = resolveHours(hours, true);
        boolean resolvedRelevanceFilterEnabled = resolveRelevanceFilterEnabled(relevanceFilterEnabled, true);
        int resolvedRelevanceFilterMinScore = resolveRelevanceFilterMinScore(relevanceFilterMinScore, true);
        ResolvedSpec rs = buildSpec(resolvedHours, showDeleted, resolvedRelevanceFilterEnabled, resolvedRelevanceFilterMinScore);
        Pageable pageable = PageRequest.of(page, PAGE_SIZE, rs.sort());
        Page<FacebookPost> postPage = facebookPostManager.findPage(rs.spec(), pageable);

        List<String> allGroups = facebookPostManager.findDistinctGroups(resolvedHours).stream()
                .sorted(String.CASE_INSENSITIVE_ORDER).toList();
        List<String> allAuthors = facebookPostManager.findDistinctAuthors(resolvedHours).stream()
                .sorted(String.CASE_INSENSITIVE_ORDER).toList();
        Set<String> summaryQueuedIds = summaryService.queuedPostIds();
        Set<String> relevanceQueuedIds = relevanceService.queuedPostIds();

        model.addAttribute("posts", postPage.getContent().stream()
                .map(p -> toRow(p, rs.groupsPreferredMap(), rs.authorsPreferredMap(), summaryQueuedIds, relevanceQueuedIds)).toList());
        model.addAttribute("hours", resolvedHours);
        model.addAttribute("showDeleted", showDeleted);
        model.addAttribute("relevanceFilterEnabled", resolvedRelevanceFilterEnabled);
        model.addAttribute("relevanceFilterMinScore", resolvedRelevanceFilterMinScore);
        model.addAttribute("currentPage", page);
        model.addAttribute("totalPages", postPage.getTotalPages());
        model.addAttribute("totalElements", postPage.getTotalElements());
        model.addAttribute("allGroups", allGroups);
        model.addAttribute("allAuthors", allAuthors);
        model.addAttribute("preferredGroupNames", rs.preferredGroups());
        model.addAttribute("preferredAuthorNames", rs.preferredAuthors());
        return "fbgroups";
    }

    @GetMapping("/api/fbgroups/page")
    public ResponseEntity<FbGroupsPageResponse> fbGroupsJson(
            @RequestParam(required = false) Integer hours,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "false") boolean showDeleted,
            @RequestParam(required = false) Boolean relevanceFilterEnabled,
            @RequestParam(required = false) Integer relevanceFilterMinScore) {
        ResolvedSpec rs = buildSpec(resolveHours(hours, false), showDeleted,
                resolveRelevanceFilterEnabled(relevanceFilterEnabled, false),
                resolveRelevanceFilterMinScore(relevanceFilterMinScore, false));
        Pageable pageable = PageRequest.of(page, PAGE_SIZE, rs.sort());
        Page<FacebookPost> postPage = facebookPostManager.findPage(rs.spec(), pageable);
        Set<String> summaryQueuedIds = summaryService.queuedPostIds();
        Set<String> relevanceQueuedIds = relevanceService.queuedPostIds();

        return ResponseEntity.ok(new FbGroupsPageResponse(
                postPage.getContent().stream()
                        .map(p -> toRow(p, rs.groupsPreferredMap(), rs.authorsPreferredMap(), summaryQueuedIds, relevanceQueuedIds)).toList(),
                postPage.getNumber(),
                postPage.getTotalPages(),
                postPage.getTotalElements(),
                Set.copyOf(rs.preferredGroups()),
                Set.copyOf(rs.preferredAuthors())
        ));
    }

    private record PostRow(Long id, String externalPostId, String groupName, String groupUrl, String author, String authorUrl,
                            String text, String translatedText, String translateTaskId, String postUrl,
                            String postedAtText, String scrapedAt, boolean preferredGroup, boolean preferredAuthor,
                            boolean deleted, String summaryText, boolean summaryQueued, String summaryError,
                            Integer relevanceScore, String relevanceReason, boolean relevanceQueued, String relevanceError) {}

    /**
     * {@code summaryQueuedIds}/{@code relevanceQueuedIds} are each fetched once per page render (see
     * {@link FacebookPostSummaryService#queuedPostIds()}/{@link FacebookPostRelevanceService#queuedPostIds()})
     * rather than per row, so restoring the "waiting…" button state on a page load/scroll costs one query
     * instead of N per widget — same idiom as {@code VacanciesController} restoring in-flight CV-match buttons.
     */
    private PostRow toRow(FacebookPost p, Map<String, Boolean> groupsPreferredMap, Map<String, Boolean> authorsPreferredMap,
                          Set<String> summaryQueuedIds, Set<String> relevanceQueuedIds) {
        String idStr = String.valueOf(p.getId());
        return new PostRow(p.getId(), p.getExternalPostId(), p.getGroupName(), p.getGroupUrl(), p.getAuthor(), p.getAuthorUrl(),
                p.getText(), p.getTranslatedText(), p.getTranslateTaskId(), p.getPostUrl(), p.getPostedAtText(),
                p.getScrapedAt() == null ? "" : p.getScrapedAt().format(DATE_FMT),
                Boolean.TRUE.equals(groupsPreferredMap.get(p.getGroupName())),
                Boolean.TRUE.equals(authorsPreferredMap.get(p.getAuthor())),
                p.isDeleted(), p.getSummaryText(), summaryQueuedIds.contains(idStr), summaryService.getLastError(p.getId()),
                p.getRelevanceScore(), p.getRelevanceReason(), relevanceQueuedIds.contains(idStr), relevanceService.getLastError(p.getId()));
    }

    public record FbGroupsPageResponse(List<PostRow> content, int number, int totalPages, long totalElements,
                                        Set<String> preferredGroupNames, Set<String> preferredAuthorNames) {}

    /**
     * Enqueues a "to-russian" translation of a post's text and marks it pending
     * ({@code facebook_posts.translate_task_id}) so any page load restores the "translating…" button
     * state and resubscribes to the SSE result (see {@code fbgroups.js}) — see
     * {@link TranslateController#enqueueForFbPost} for the DB write-back once it finishes. Idempotent:
     * a post already pending returns its existing task id instead of enqueueing a second request,
     * unless that pending task is older than {@link #STALE_TRANSLATE_TASK_AGE} (treated as orphaned).
     */
    @PostMapping("/api/fbgroups/{id}/translate")
    public ResponseEntity<Map<String, String>> translatePost(@PathVariable Long id) {
        FacebookPost post = facebookPostManager.findById(id).orElse(null);
        if (post == null) {
            return ResponseEntity.notFound().build();
        }
        boolean stale = post.getTranslateTaskStartedAt() != null
                && Duration.between(post.getTranslateTaskStartedAt(), LocalDateTime.now()).compareTo(STALE_TRANSLATE_TASK_AGE) > 0;
        if (post.getTranslateTaskId() != null && !stale) {
            return ResponseEntity.ok(Map.of("id", post.getTranslateTaskId()));
        }
        if (post.getText() == null || post.getText().isBlank()) {
            return ResponseEntity.badRequest().build();
        }
        String taskId = translateController.enqueueForFbPost(id, post.getText());
        facebookPostManager.startTranslateTask(id, taskId);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("id", taskId));
    }

    /** Soft-deletes a post — see {@link FacebookPost#isDeleted()}. Excluded from the default view; still returned when {@code showDeleted=true}. */
    @PostMapping("/api/fbgroups/{id}/delete")
    public ResponseEntity<Void> deletePost(@PathVariable Long id) {
        return facebookPostManager.markDeleted(id) ? ResponseEntity.ok().build() : ResponseEntity.notFound().build();
    }

    /** Enqueues a {@link FacebookPostSummaryService} 3-6 word gist of a post's text — the "summarize" widget in the "Опубликовано" column. Async request-reply: the client polls {@link #summarizeStatus} until {@code queued} turns false, see {@code fbgroups.js}. */
    @PostMapping("/api/fbgroups/{id}/summarize")
    public ResponseEntity<Map<String, Object>> summarizePost(@PathVariable Long id) {
        if (facebookPostManager.findById(id).isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        summaryService.enqueue(id);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("queued", true));
    }

    @GetMapping("/api/fbgroups/{id}/summarize")
    public ResponseEntity<Map<String, Object>> summarizeStatus(@PathVariable Long id) {
        FacebookPost post = facebookPostManager.findById(id).orElse(null);
        if (post == null) {
            return ResponseEntity.notFound().build();
        }
        Map<String, Object> body = new HashMap<>();
        body.put("summary", post.getSummaryText());
        body.put("queued", summaryService.isQueued(id));
        body.put("error", summaryService.getLastError(id));
        return ResponseEntity.ok(body);
    }

    /** Clears the stored gist (and any queued-but-not-run request) — the "×" on the summary panel, so the widget goes back to its button state and can be regenerated. */
    @DeleteMapping("/api/fbgroups/{id}/summarize")
    public ResponseEntity<Void> clearSummary(@PathVariable Long id) {
        summaryService.clear(id);
        return ResponseEntity.noContent().build();
    }

    /** Enqueues a {@link FacebookPostRelevanceService} 0-100 "how needed" score for a post — the "analyze relevance" widget next to the summarize star in the "Опубликовано" column. Async request-reply: the client polls {@link #relevanceStatus} until {@code queued} turns false, see {@code fbgroups.js}. */
    @PostMapping("/api/fbgroups/{id}/relevance")
    public ResponseEntity<Map<String, Object>> analyzeRelevance(@PathVariable Long id) {
        if (facebookPostManager.findById(id).isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        relevanceService.enqueue(id);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("queued", true));
    }

    @GetMapping("/api/fbgroups/{id}/relevance")
    public ResponseEntity<Map<String, Object>> relevanceStatus(@PathVariable Long id) {
        FacebookPost post = facebookPostManager.findById(id).orElse(null);
        if (post == null) {
            return ResponseEntity.notFound().build();
        }
        Map<String, Object> body = new HashMap<>();
        body.put("score", post.getRelevanceScore());
        body.put("reason", post.getRelevanceReason());
        body.put("queued", relevanceService.isQueued(id));
        body.put("error", relevanceService.getLastError(id));
        return ResponseEntity.ok(body);
    }

    /** Clears the stored verdict (and any queued-but-not-run request) — the "×" on the relevance badge, so the widget goes back to its button state and can be regenerated. */
    @DeleteMapping("/api/fbgroups/{id}/relevance")
    public ResponseEntity<Void> clearRelevance(@PathVariable Long id) {
        relevanceService.clear(id);
        return ResponseEntity.noContent().build();
    }

    private record QueueStatusResponse(int queueSize, long etaSeconds) {}

    /**
     * Backs the FB Groups page's queue-status line at the top of the page — current size +
     * approximate remaining time for JUST the "summarize" + "analyze relevance" background requests
     * ({@link RateLimiterService#queueEtaForTypes}), not the whole shared {@code llm_processing_queue}
     * (which also carries CV-match, translate, etc.). Both request types ride the same lane
     * ({@code RateLimiterService#laneFor}), so they're reported as one combined figure rather than two
     * independent ones — polled periodically by {@code fbgroups.js}.
     */
    @GetMapping("/api/fbgroups/queue-status")
    public ResponseEntity<QueueStatusResponse> queueStatus() {
        RateLimiterService.QueueEta combined = rateLimiterService.queueEtaForTypes(
                RateLimiterService.RequestType.SUMMARIZE_FB_POST, RateLimiterService.RequestType.RELEVANCE_FB_POST);
        return ResponseEntity.ok(new QueueStatusResponse(combined.count(), combined.etaSeconds()));
    }

    private record TopicTagRow(Long id, String text, boolean positive, String postText) {}

    private static TopicTagRow toTopicRow(FacebookTopicTag tag) {
        return new TopicTagRow(tag.getId(), tag.getText(), tag.isPositive(), tag.getPostText());
    }

    /** The "Ключевые темы" table below the FB Posts card — every summary gist tagged so far via the pill's hover +/- buttons. */
    @GetMapping("/api/fbgroups/topics")
    public ResponseEntity<List<TopicTagRow>> topicTags() {
        return ResponseEntity.ok(topicTagManager.findAll().stream().map(FacebookGroupsController::toTopicRow).toList());
    }

    private record TopicTagRequest(String text, boolean positive, String postText) {}

    /** Tags a summary gist as relevant/irrelevant (green/red row) — upserts by {@code text}, so re-clicking the other icon on an already-tagged pill just flips it. Also (re-)embeds the tag for {@link FacebookPostRelevanceService}'s RAG grounding — best-effort, a failure there just means this tag won't surface until the next backfill pass. */
    @PostMapping("/api/fbgroups/topics")
    public ResponseEntity<TopicTagRow> addTopicTag(@RequestBody TopicTagRequest request) {
        if (request.text() == null || request.text().isBlank()) {
            return ResponseEntity.badRequest().build();
        }
        FacebookTopicTag tag = topicTagManager.upsert(request.text().trim(), request.positive(), request.postText());
        topicTagEmbeddingService.embedAndStore(tag.getId(), tag.getText());
        return ResponseEntity.ok(toTopicRow(tag));
    }

    /** Removes a row from the "Ключевые темы" table entirely — the row's trash button. */
    @DeleteMapping("/api/fbgroups/topics/{id}")
    public ResponseEntity<Void> deleteTopicTag(@PathVariable Long id) {
        return topicTagManager.delete(id) ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }
}

package com.jobsearcher.manager;

import com.jobsearcher.model.LinkedinPost;
import com.jobsearcher.model.LinkedinPostComment;
import com.jobsearcher.repository.LinkedinPostCommentRepository;
import com.jobsearcher.repository.LinkedinPostRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Persists LinkedIn posts as a tree (post + comments) from the loosely-typed maps the Chrome extension
 * scrapes. Saving is always an explicit command from the external LLM — nothing here is called by the
 * scraper itself.
 */
@Service
public class LinkedinPostManager {

    /** Newest posts a device is ever asked to hold. */
    private static final int VISIBLE_LIMIT = 500;

    private static final int MIN_REAL_ID_DIGITS = 16;
    private static final List<String> SHORT_LINK_PREFIXES = List.of("https://lnkd.in/", "http://lnkd.in/");

    private final LinkedinPostRepository posts;
    private final LinkedinPostCommentRepository comments;

    public LinkedinPostManager(LinkedinPostRepository posts, LinkedinPostCommentRepository comments) {
        this.posts = posts;
        this.comments = comments;
    }

    /**
     * Upserts the post by its external id. {@code scraped.comments} == null keeps the stored comment tree
     * untouched (a search-result save must not wipe comments fetched earlier); a list replaces it.
     */
    @Transactional
    public LinkedinPost save(Map<String, Object> scraped, String searchKeywords) {
        String externalId = str(scraped.get("urn"));
        if (externalId == null) throw new IllegalArgumentException("post has no urn");
        LinkedinPost post = posts.findByExternalId(externalId).orElseGet(() -> new LinkedinPost(externalId));
        if (searchKeywords != null) post.setSearchKeywords(searchKeywords);
        post.setAuthor(str(scraped.get("author")));
        post.setAuthorUrl(str(scraped.get("authorUrl")));
        post.setAuthorHeadline(str(scraped.get("authorHeadline")));
        String text = str(scraped.get("text"));
        post.setText(text != null ? text : "");
        post.setPostUrl(realPermalink(str(scraped.get("url"))));
        post.setPostedAtText(str(scraped.get("postedAtText")));
        post.setReactionsCount(integer(scraped.get("reactions")));
        post.setCommentsCount(integer(scraped.get("commentsCount")));
        post.setDeleted(false);

        if (scraped.get("comments") instanceof List<?> raw) {
            post = posts.saveAndFlush(post);
            replaceComments(post, raw);
            post.setCommentsSyncedAt(LocalDateTime.now());
        }
        return posts.save(post);
    }

    /**
     * Keeps only openable permalinks: LinkedIn's own "Copy link to post" short links (lnkd.in/p/...) or full URLs
     * carrying a real post id (19 digits). Links built from synthetic ids are dropped so the phone never opens a dead one.
     */
    private static String realPermalink(String url) {
        if (url == null) return null;
        if (SHORT_LINK_PREFIXES.stream().anyMatch(url::startsWith)) return url;
        return url.replaceAll("\\D", "").length() >= MIN_REAL_ID_DIGITS ? url : null;
    }

    private void replaceComments(LinkedinPost post, List<?> raw) {
        comments.deleteByPostId(post.getId());
        List<LinkedinPostComment> rows = new ArrayList<>();
        int position = 0;
        for (Object o : raw) {
            if (!(o instanceof Map<?, ?> m)) continue;
            LinkedinPostComment c = new LinkedinPostComment(post.getId(), position++);
            c.setExternalId(str(m.get("id")));
            c.setParentExternalId(str(m.get("parentId")));
            c.setAuthor(str(m.get("author")));
            c.setAuthorUrl(str(m.get("authorUrl")));
            c.setAuthorHeadline(str(m.get("authorHeadline")));
            c.setText(str(m.get("text")));
            c.setPostedAtText(str(m.get("postedAtText")));
            c.setLikesCount(integer(m.get("likes")));
            rows.add(c);
        }
        comments.saveAll(rows);
    }

    public Optional<LinkedinPost> findById(Long id) {
        return posts.findById(id);
    }

    public List<LinkedinPost> findVisible() {
        return posts.findVisible(PageRequest.of(0, VISIBLE_LIMIT));
    }

    public List<LinkedinPostComment> commentsOf(Long postId) {
        return comments.findByPostIdOrderByPositionAsc(postId);
    }

    public List<LinkedinPostComment> commentsOf(Collection<Long> postIds) {
        return postIds.isEmpty() ? List.of() : comments.findByPostIdInOrderByPostIdAscPositionAsc(postIds);
    }

    @Transactional
    public void markDeleted(Long id) {
        posts.findById(id).ifPresent(p -> {
            p.setDeleted(true);
            posts.save(p);
        });
    }

    private static String str(Object o) {
        if (o == null) return null;
        String s = String.valueOf(o).trim();
        return s.isEmpty() ? null : s;
    }

    private static Integer integer(Object o) {
        if (o instanceof Number n) return n.intValue();
        try {
            return o == null ? null : Integer.valueOf(String.valueOf(o).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}

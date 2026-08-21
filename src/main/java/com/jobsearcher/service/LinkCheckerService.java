package com.jobsearcher.service;

import com.jobsearcher.config.JobSearcherProperties;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.model.LinkStatus;
import com.jobsearcher.repository.JobPostingRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Periodically re-checks {@link JobPosting#getUrl()} for postings whose {@code linkCheckedAt} has
 * gone stale, classifying each as {@link LinkStatus#GONE}/{@link LinkStatus#CLOSED}/
 * {@link LinkStatus#NOT_ACCEPTING}/{@link LinkStatus#ALIVE} — surfaced as the title-column status
 * icon in {@code renderJobRow} (see {@code utils.js}). One virtual thread per URL in the batch
 * (cheap, the work is entirely I/O-bound), but actual outbound connections are capped by
 * {@link #concurrencyLimiter} at {@code job-searcher.link-check.max-concurrency} — otherwise a
 * full batch (default 40 rows) would open that many concurrent outbound connections at once,
 * competing with everything else sharing the app's egress (scrapers, LLM calls) for the same
 * network path (see {@code JobSearcherProperties.LinkCheck}).
 */
@Service
public class LinkCheckerService {

    private static final Logger log = LoggerFactory.getLogger(LinkCheckerService.class);

    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    /** Phrases checked against the lower-cased response body when the request itself succeeded (2xx, not redirected to root). English + Polish, since those are this app's dominant sources. */
    private static final List<String> NOT_ACCEPTING_PHRASES = List.of(
            "no longer accepting applications",
            "not accepting applications",
            "applications are closed",
            "przestał przyjmować zgłoszenia",
            "nie przyjmuje już zgłoszeń"
    );

    private static final List<String> CLOSED_PHRASES = List.of(
            "position has been filled",
            "job has been filled",
            "this position is closed",
            "this job is closed",
            "vacancy is closed",
            "ogłoszenie nieaktualne",
            "oferta nieaktualna",
            "rekrutacja zakończona"
    );

    private final JobPostingRepository repository;
    private final JobSearcherProperties properties;
    private final HttpClient httpClient;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    /** Bounds how many {@link #classify} calls may hold an open outbound connection at once, independent of batch size — see the class javadoc. */
    private final Semaphore concurrencyLimiter;

    public LinkCheckerService(JobPostingRepository repository, JobSearcherProperties properties) {
        this.repository = repository;
        this.properties = properties;
        this.httpClient = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.ALWAYS)
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        this.concurrencyLimiter = new Semaphore(Math.max(1, properties.getLinkCheck().getMaxConcurrency()));
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) executor.shutdownNow();
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    @Scheduled(fixedDelayString = "${job-searcher.link-check.interval:300000}", initialDelay = 60_000)
    public void checkBatch() {
        JobSearcherProperties.LinkCheck config = properties.getLinkCheck();
        if (!config.isEnabled()) return;

        LocalDateTime staleBefore = LocalDateTime.now().minus(Duration.ofMillis(config.getStaleAfter()));
        Pageable pageable = PageRequest.of(0, Math.max(1, config.getBatchSize()));
        List<JobPosting> batch = repository.findStaleLinkChecks(staleBefore, pageable);
        if (batch.isEmpty()) return;

        log.info("LinkChecker: checking {} stale link(s)", batch.size());
        List<CompletableFuture<Void>> futures = batch.stream()
                .map(job -> CompletableFuture.runAsync(() -> checkOne(job), executor))
                .toList();
        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
    }

    private void checkOne(JobPosting job) {
        LinkStatus status;
        try {
            concurrencyLimiter.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        try {
            status = classify(job.getUrl());
        } finally {
            concurrencyLimiter.release();
        }
        try {
            repository.updateLinkStatus(job.getId(), status, LocalDateTime.now());
        } catch (Exception e) {
            log.warn("LinkChecker: failed to persist status for job {}: {}", job.getId(), e.toString());
        }
    }

    private LinkStatus classify(String url) {
        if (url == null || url.isBlank()) return LinkStatus.UNKNOWN;

        URI original;
        try {
            original = URI.create(url);
        } catch (IllegalArgumentException e) {
            return LinkStatus.UNKNOWN;
        }

        try {
            HttpRequest request = HttpRequest.newBuilder(original)
                    .timeout(Duration.ofMillis(properties.getLinkCheck().getTimeoutMs()))
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "text/html,application/xhtml+xml")
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            int statusCode = response.statusCode();

            if (statusCode == 404 || statusCode == 410) return LinkStatus.GONE;
            // Anything else non-2xx (403 bot-block, 5xx transient, ...) is ambiguous — don't guess dead.
            if (statusCode < 200 || statusCode >= 300) return LinkStatus.UNKNOWN;

            URI finalUri = response.uri();
            boolean sameHost = finalUri.getHost() != null && finalUri.getHost().equalsIgnoreCase(original.getHost());
            boolean redirected = !finalUri.equals(original);
            boolean landedOnRoot = finalUri.getPath() == null || finalUri.getPath().isBlank() || finalUri.getPath().equals("/");
            if (sameHost && redirected && landedOnRoot) return LinkStatus.GONE;

            String body = response.body();
            if (body != null && !body.isBlank()) {
                String lower = body.toLowerCase(Locale.ROOT);
                if (containsAny(lower, NOT_ACCEPTING_PHRASES)) return LinkStatus.NOT_ACCEPTING;
                if (containsAny(lower, CLOSED_PHRASES)) return LinkStatus.CLOSED;
            }
            return LinkStatus.ALIVE;
        } catch (Exception e) {
            log.debug("LinkChecker: check failed for [{}]: {}", url, e.toString());
            return LinkStatus.UNKNOWN;
        }
    }

    private static boolean containsAny(String haystack, List<String> needles) {
        for (String needle : needles) {
            if (haystack.contains(needle)) return true;
        }
        return false;
    }
}

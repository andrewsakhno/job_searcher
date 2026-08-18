package com.jobsearcher.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.config.DefaultValuesConfig;
import com.jobsearcher.manager.JobApplicationEmailMatchManager;
import com.jobsearcher.manager.JsPropertyManager;
import com.jobsearcher.manager.KnowledgeBankManager;
import com.jobsearcher.manager.ModelOverrideManager;
import com.jobsearcher.model.JobApplicationEmailMatch;
import com.jobsearcher.model.JsProperty;
import com.jobsearcher.model.KnowledgeBankEntry;
import com.jobsearcher.model.JobPosting;
import com.jobsearcher.service.llm.LLMAbstractEngine;
import com.jobsearcher.service.llm.LlmProvider;
import com.jobsearcher.service.mail.AbstractMailFetcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Owns the vacancy-matching heuristic and the per-email LLM classification for the {@code /applications}
 * page. It no longer talks to Gmail directly or drives its own mailbox scan: {@link GmailInboxSyncService}'s
 * background full-mailbox backfill now walks the local {@code gmail_inbox_messages} mirror page by page and
 * calls {@link #matchAgainstApplied(List, AbstractMailFetcher.MailMessage)} once per message, so this class
 * is a pure matcher/classifier with no Gmail listing/fetching, no {@code gmail_seen_messages} skip-list, and
 * no HTTP-request-thread scan of its own.
 *
 * <p><strong>Two-part design, per the explicit "only manual, via a button, no scheduled task"
 * preference:</strong>
 * <ul>
 *   <li>Matching one already-fetched message to applied vacancies and inserting pending
 *       {@link JobApplicationEmailMatch} rows happens in {@link #matchAgainstApplied}, invoked by the
 *       background sync worker (not on the HTTP request thread).</li>
 *   <li>Only the per-email classification rides the durable, rate-limited queue, via
 *       {@link RateLimiterService#enqueuePersisted} with
 *       {@link RateLimiterService.RequestType#EMAIL_CLASSIFY} — the same shared {@code queueLane} every
 *       other LLM call in this app uses (mirroring how {@code CV_GENERATE}'s payload carries only a key
 *       and the handler re-reads the full row from the DB, rather than pushing content through the queue).</li>
 * </ul>
 *
 * <p><strong>Matching heuristic (deliberately simple — v1, per explicit user request).</strong> Not a
 * fuzzy-matcher: it lowercases and strips a company name to alphanumerics (dropping a small fixed list
 * of legal suffixes), reduces the sender domain to its registrable label (second-to-last dot-separated
 * label, a cheap public-suffix heuristic — no PSL library), and matches when either normalized string
 * contains the other as a substring. Good enough to link "ACME Sp. z o.o." to {@code jobs.acme.io}; it
 * will miss rebrandings and generic ATS domains (greenhouse.io, workday), which is acceptable for v1.
 *
 * <p><strong>Knowledge bank context in classification.</strong> Before classifying, {@link #runClassify}
 * fetches this vacancy's resolved {@link KnowledgeBankEntry} rows via
 * {@link KnowledgeBankManager#findByJobId} (the vacancy-scoped lookup, deliberately <em>not</em>
 * the cross-vacancy {@code findAll()} memory that CV generation injects — email classification for one
 * application only sees knowledge-bank facts that arose for THAT vacancy's own CV generation, i.e. how the
 * candidate positioned themselves for this specific application) and, when non-empty, appends them as a
 * trusted, candidate-authored context block between the injection guard and the untrusted {@code EMAIL:}
 * section. When there are none the prompt is byte-for-byte unchanged.
 */
@Service
public class ApplicationEmailMatchService {

    private static final Logger log = LoggerFactory.getLogger(ApplicationEmailMatchService.class);

    /** Per-request-type model override for email classification — {@code "PROVIDER|MODEL"} composite (see {@link RateLimiterService#splitModelOverride}), resolved and fixed into the queue payload at enqueue time. */
    public static final String MODEL_OVERRIDE_KEY = "email_classify_model_override";

    /** `js_properties` key holding the email-classification prompt text — user-editable on `/prompts`, falling back to {@code default-values.yml}'s {@code email_classify_prompt} ({@link DefaultValuesConfig#getEmailClassifyPrompt()}) when unset/blank. */
    public static final String PROMPT_KEY = "email_classify_prompt";

    /** Same fence-stripping as {@code CvMatchService}/{@code CvGenerationService} — models sometimes wrap JSON in ```. */
    private static final Pattern CODE_FENCE = Pattern.compile("```(?:json)?\\s*([\\s\\S]*?)\\s*```");

    /** Common legal-entity suffixes stripped when normalizing a company name (small fixed list, not a PSL). */
    private static final List<String> LEGAL_SUFFIXES = List.of(
            "spzoo", "sp z o o", "llc", "inc", "sa", "gmbh", "ltd", "ltda", "bv", "srl", "oy", "ab", "as", "plc", "co");

    /**
     * Free personal-mail provider domain labels — excluded from the domain-label match, since a recruiter
     * writing from a personal address can't be pinned to a company by domain alone. Deliberately only the
     * free-mail hosts, not corporate domains like {@code google.com}/{@code microsoft.com} (those should
     * still match a vacancy at that company).
     */
    private static final Set<String> GENERIC_DOMAIN_LABELS = Set.of(
            "gmail", "googlemail", "outlook", "hotmail", "live", "yahoo", "ymail", "icloud", "me",
            "proton", "protonmail", "gmx", "aol", "yandex", "mail");

    private final RateLimiterService rateLimiterService;
    private final JobApplicationEmailMatchManager matchManager;
    private final KnowledgeBankManager knowledgeBankManager;
    private final ModelOverrideManager modelOverrideManager;
    private final JsPropertyManager jsPropertyManager;
    private final DefaultValuesConfig defaultValuesConfig;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public ApplicationEmailMatchService(RateLimiterService rateLimiterService,
                                        JobApplicationEmailMatchManager matchManager,
                                        KnowledgeBankManager knowledgeBankManager,
                                        ModelOverrideManager modelOverrideManager,
                                        JsPropertyManager jsPropertyManager,
                                        DefaultValuesConfig defaultValuesConfig) {
        this.rateLimiterService = rateLimiterService;
        this.matchManager = matchManager;
        this.knowledgeBankManager = knowledgeBankManager;
        this.modelOverrideManager = modelOverrideManager;
        this.jsPropertyManager = jsPropertyManager;
        this.defaultValuesConfig = defaultValuesConfig;
        rateLimiterService.registerHandler(RateLimiterService.RequestType.EMAIL_CLASSIFY, this::runClassify);
    }

    /** Outcome of matching one Gmail message against a caller-supplied list of applied vacancies. */
    public record MatchOutcome(int matchedCount, List<String> queuedIds) {}

    /**
     * Matches one already-fetched Gmail message against a caller-supplied snapshot of applied vacancies,
     * recording each new {@link JobApplicationEmailMatch} and enqueuing its LLM classification. Extracted
     * from the former {@code checkForNewMatches} per-message loop so the background {@link GmailInboxSyncService}
     * backfill can drive matching one message at a time from its own page loop; this class no longer lists or
     * fetches Gmail itself.
     *
     * <p>Builds company-name-vs-sender-domain candidates via {@link #companyMatchesSender} (the unchanged v1
     * heuristic). A single company can have several applied vacancies with different titles, so when this
     * yields more than one candidate we disambiguate down to the vacancy the email is actually about (title
     * mention, then recency) via {@link #resolveAmbiguousMatch} rather than fanning the match out to every
     * posting at that company. Each selected job that doesn't already have a match row for this message gets a
     * new pending row + an {@code EMAIL_CLASSIFY} job enqueued. When {@code applied} is empty or no vacancy's
     * company matches this message's sender at all, returns {@code new MatchOutcome(0, List.of())} cheaply —
     * short-circuiting before any disambiguation work (the same shortcut as the old loop's {@code continue}).
     */
    public MatchOutcome matchAgainstApplied(List<JobPosting> applied, AbstractMailFetcher.MailMessage msg) {
        if (applied == null || applied.isEmpty()) return new MatchOutcome(0, List.of());

        List<JobPosting> candidates = new ArrayList<>();
        for (JobPosting job : applied) {
            if (companyMatchesSender(job.getCompany(), msg.senderDomain())) candidates.add(job);
        }
        if (candidates.isEmpty()) return new MatchOutcome(0, List.of());

        boolean ambiguous = candidates.size() > 1;
        List<JobPosting> selected = ambiguous ? resolveAmbiguousMatch(candidates, msg) : candidates;

        List<String> queuedIds = new ArrayList<>();
        int matchedCount = 0;
        for (JobPosting job : selected) {
            // Date gate: only emails that arrived strictly AFTER the application was submitted count as a
            // reply. Skip creating a match row when the message is not newer than the vacancy's appliedAt
            // (both timestamps present) — but leave resolveAmbiguousMatch's title/recency logic above, which
            // already ran over the full same-company candidate set, untouched. If either timestamp is null we
            // don't gate (nothing reliable to compare), preserving the old behaviour.
            if (job.getAppliedAt() != null && msg.receivedAt() != null
                    && !msg.receivedAt().isAfter(job.getAppliedAt())) {
                log.info("Applications match: skipping Gmail message {} for vacancy {} — received {} not after appliedAt {} (date gate)",
                        msg.id(), job.getJobId(), msg.receivedAt(), job.getAppliedAt());
                continue;
            }
            if (matchManager.exists(job.getJobId(), msg.id())) continue;

            JobApplicationEmailMatch row = matchManager.save(new JobApplicationEmailMatch(
                    job.getJobId(), msg.id(), msg.senderEmail(), msg.senderDomain(),
                    msg.subject(), msg.snippet(), msg.bodyText(), msg.receivedAt()));
            matchedCount++;
            String[] override = RateLimiterService.splitModelOverride(
                    modelOverrideManager.findValueByKey(MODEL_OVERRIDE_KEY).orElse(""));
            Map<String, String> payload = new HashMap<>();
            payload.put("matchId", String.valueOf(row.getId()));
            payload.put("source", "webapp:ApplicationEmailMatchService (Gmail reply auto-matched to a vacancy, classifying reply type)");
            if (!override[0].isEmpty()) {
                payload.put("llmProvider", override[0]);
                payload.put("llmModel", override[1]);
            }
            String queueId = rateLimiterService.enqueuePersisted(
                    RateLimiterService.RequestType.EMAIL_CLASSIFY, payload);
            queuedIds.add(queueId);
            if (ambiguous) {
                log.info("Applications match: matched Gmail message {} (from {}) to vacancy {} ({}) after disambiguating {} same-company candidates, classification queued as {}",
                        msg.id(), msg.senderDomain(), job.getJobId(), job.getCompany(), candidates.size(), queueId);
            } else {
                log.info("Applications match: matched Gmail message {} (from {}) to vacancy {} ({}), classification queued as {}",
                        msg.id(), msg.senderDomain(), job.getJobId(), job.getCompany(), queueId);
            }
        }
        return new MatchOutcome(matchedCount, queuedIds);
    }

    // --- matching heuristic (simple v1) ---

    /**
     * Whether the sender domain plausibly belongs to {@code company}: normalize both and test mutual
     * substring containment. Generic mail-provider domains (gmail, outlook, …) never match — a recruiter
     * writing from a personal Gmail can't be pinned to a company by domain alone.
     */
    boolean companyMatchesSender(String company, String senderDomain) {
        String normCompany = normalizeCompany(company);
        String domainLabel = domainLabel(senderDomain);
        if (normCompany.isBlank() || domainLabel.isBlank()) return false;
        if (GENERIC_DOMAIN_LABELS.contains(domainLabel)) return false;
        return normCompany.contains(domainLabel) || domainLabel.contains(normCompany);
    }

    /** Lowercase, strip a trailing legal suffix, then keep only alphanumerics (e.g. "ACME Sp. z o.o." → "acme"). */
    String normalizeCompany(String company) {
        if (company == null) return "";
        String lower = company.toLowerCase().trim();
        String alnumSpaced = lower.replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim();
        for (String suffix : LEGAL_SUFFIXES) {
            if (alnumSpaced.endsWith(" " + suffix)) {
                alnumSpaced = alnumSpaced.substring(0, alnumSpaced.length() - suffix.length()).trim();
            }
        }
        return alnumSpaced.replaceAll("[^a-z0-9]", "");
    }

    /**
     * The registrable label of a domain — a cheap heuristic taking the second-to-last dot-separated
     * label ({@code jobs.acme.io} → {@code acme}, {@code acme.com} → {@code acme}), lower-cased and
     * reduced to alphanumerics. Deliberately no public-suffix-list library.
     */
    String domainLabel(String domain) {
        if (domain == null || domain.isBlank()) return "";
        String[] parts = domain.toLowerCase().trim().split("\\.");
        String label = parts.length >= 2 ? parts[parts.length - 2] : parts[0];
        return label.replaceAll("[^a-z0-9]", "");
    }

    // --- title/recency disambiguation ---

    /**
     * Resolves an ambiguous company match — more than one applied vacancy at the same company whose sender
     * matched this message — down to the vacancy(ies) the email is actually about, using ordinary text/date
     * logic only (no LLM):
     * <ol>
     *   <li><strong>Title mention</strong>: keep only candidates whose {@code job.getTitle()} appears as a
     *       normalized whole-phrase substring (via {@link #normalizeForTitleMatch}) in the message's
     *       subject+body — transactional ATS emails usually embed the applied job title verbatim (e.g. the
     *       Polish "…aplikację na stanowisko Senior Java Developer"). If exactly one candidate's title is
     *       mentioned, that is the answer; if several are, narrow to them before the recency step; if none
     *       are, keep the full candidate list.</li>
     *   <li><strong>Recency</strong>: among the remaining candidates, pick the single one whose
     *       {@code appliedAt} is closest in absolute time to the message's {@code receivedAt}
     *       ({@link Duration#between}{@code .abs()}), when there is a unique closest one.</li>
     *   <li><strong>Safe fallback</strong>: if still tied (e.g. identical {@code appliedAt} or missing
     *       timestamps), return every remaining candidate — the same fan-out as before, so a real match is
     *       never silently dropped.</li>
     * </ol>
     */
    List<JobPosting> resolveAmbiguousMatch(List<JobPosting> candidates, AbstractMailFetcher.MailMessage msg) {
        String body = msg.bodyText() != null ? msg.bodyText() : msg.snippet();
        String emailText = normalizeForTitleMatch(nullSafe(msg.subject()) + " " + nullSafe(body));

        List<JobPosting> titleMatched = new ArrayList<>();
        for (JobPosting job : candidates) {
            String normTitle = normalizeForTitleMatch(job.getTitle());
            if (!normTitle.isBlank() && emailText.contains(normTitle)) titleMatched.add(job);
        }
        if (titleMatched.size() == 1) return titleMatched;

        // 0 or >1 title mentions: prefer narrowing to the title-mentioned candidates when there are any,
        // otherwise keep disambiguating over the full candidate list.
        List<JobPosting> remaining = titleMatched.isEmpty() ? candidates : titleMatched;
        if (remaining.size() <= 1) return remaining;

        // Recency: the candidate whose application is closest in time to the message wins, when unique.
        LocalDateTime received = msg.receivedAt();
        JobPosting best = null;
        Duration bestGap = null;
        boolean tie = false;
        for (JobPosting job : remaining) {
            LocalDateTime appliedAt = job.getAppliedAt();
            if (appliedAt == null || received == null) continue;
            Duration gap = Duration.between(appliedAt, received).abs();
            if (bestGap == null || gap.compareTo(bestGap) < 0) {
                best = job;
                bestGap = gap;
                tie = false;
            } else if (gap.equals(bestGap)) {
                tie = true;
            }
        }
        if (best != null && !tie) return List.of(best);

        // Still tied (or timestamps missing) — never silently drop a real match.
        return remaining;
    }

    /**
     * Normalizes free text for whole-phrase title containment: lower-cases, folds Polish diacritics to ASCII
     * (Unicode NFD decomposition + stripping combining marks, with {@code ł} mapped to {@code l} manually
     * since it does not decompose via NFD), keeps only alphanumerics and spaces, and collapses whitespace —
     * so a normalized {@code job.getTitle()} can be a straight substring test against a normalized
     * subject+body (mirroring the simple substring checks in {@link #companyMatchesSender}).
     */
    String normalizeForTitleMatch(String text) {
        if (text == null) return "";
        String mapped = text.toLowerCase().replace('ł', 'l');
        String decomposed = Normalizer.normalize(mapped, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        return decomposed.replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim();
    }

    // --- LLM classification handler ---

    /**
     * {@code EMAIL_CLASSIFY} handler (registered in the constructor, run by {@code RateLimiterService}'s
     * shared worker once dequeued): reads the pending {@link JobApplicationEmailMatch} row by id, asks
     * the active engine to classify it as exactly one of {@code INTERVIEW}/{@code REJECTION}/{@code OTHER}
     * with a one-line reason, and writes the outcome back. The email's subject+body is untrusted,
     * externally-controlled text, so it is wrapped via {@link PromptSafety#wrapUntrusted} /
     * {@link PromptSafety#INJECTION_GUARD} (reused, not re-implemented). When this vacancy has resolved
     * {@link KnowledgeBankEntry} rows (via {@link KnowledgeBankManager#findByJobId} on
     * {@code match.getJobId()} — vacancy-scoped, not the cross-vacancy {@code findAll()} CV generation
     * uses), they are appended as a trusted, structurally-distinct context block (candidate-authored, so
     * <em>not</em> wrapped as untrusted) between the injection guard and the {@code EMAIL:} section, to help
     * interpret ambiguous references; when there are none the prompt is byte-for-byte identical to before
     * this addition (no empty block), preserving behaviour/prompt-caching for the common case. An unexpected
     * classification value falls back to {@code OTHER} rather than failing; any thrown exception propagates
     * so {@code RateLimiterService.pollResult} surfaces it as {@code FAILED} (same as other handlers).
     */
    Map<String, Object> runClassify(Map<String, String> payload) throws Exception {
        Long matchId = Long.valueOf(payload.get("matchId"));
        JobApplicationEmailMatch match = matchManager.findById(matchId)
                .orElseThrow(() -> new IllegalStateException("Email match row not found: " + matchId));

        String content = match.getBodyText() != null && !match.getBodyText().isBlank()
                ? match.getBodyText() : match.getSnippet();
        // Vacancy-specific resolved knowledge-bank facts (candidate-authored, trusted) — NOT the
        // cross-vacancy findAll() memory CV generation uses; only facts raised for THIS vacancy's own
        // CV generation are relevant to how the candidate positioned themselves for this application.
        String clarificationsBlock = clarificationsBlock(
                knowledgeBankManager.findByJobId(match.getJobId()));
        String basePrompt = jsPropertyManager.findById(PROMPT_KEY).map(JsProperty::getValue)
                .filter(v -> !v.isBlank()).orElse(defaultValuesConfig.getEmailClassifyPrompt());
        String prompt = basePrompt + "\n\n"
                + PromptSafety.INJECTION_GUARD
                + clarificationsBlock
                + "\n\nEMAIL:\n" + PromptSafety.wrapUntrusted(
                        "Subject: " + nullSafe(match.getSubject()) + "\n\n" + nullSafe(content));

        log.info("Email classify: LLM request for matchId={} (jobId={}, {} chars)",
                matchId, match.getJobId(), prompt.length());
        // Provider+model override fixed into the payload at enqueue time; use it if present, else the
        // globally-active engine. A one-word classification doesn't need the heaviest configured model —
        // prefer the lightest (or the pinned override model) via the 3-arg submitFrom, falling back
        // toward the heaviest only if it can't get an answer (see LLMAbstractEngine#submitFrom).
        LLMAbstractEngine engine = payload.containsKey("llmProvider")
                ? rateLimiterService.getEngine(LlmProvider.valueOf(payload.get("llmProvider")))
                : rateLimiterService.getEngine();
        String model = payload.getOrDefault("llmModel", "");
        String response = engine.submitFrom(prompt, model, true);
        log.info("Email classify: LLM response for matchId={} ({} chars): {}", matchId, response.length(), response);

        String json = stripCodeFence(response);
        String classification;
        String reason;
        try {
            JsonNode root = objectMapper.readTree(json);
            classification = normalizeClassification(root.path("classification").asText(""));
            reason = root.path("reason").asText("");
        } catch (Exception e) {
            classification = JobApplicationEmailMatch.OTHER;
            reason = "Model returned unparseable JSON: " + e.getMessage();
            log.warn("Email classify: unparseable response for matchId={}, defaulting to OTHER: {}", matchId, e.getMessage());
        }

        matchManager.applyClassification(matchId, classification, reason);
        log.info("Email classify: matchId={} classified as {} ({})", matchId, classification, reason);
        return Map.of("matchId", String.valueOf(matchId), "classification", classification);
    }

    /** Maps the model's value onto one of the three allowed labels, falling back to {@code OTHER}. */
    private String normalizeClassification(String raw) {
        String upper = raw == null ? "" : raw.trim().toUpperCase();
        return switch (upper) {
            case JobApplicationEmailMatch.INTERVIEW -> JobApplicationEmailMatch.INTERVIEW;
            case JobApplicationEmailMatch.REJECTION -> JobApplicationEmailMatch.REJECTION;
            default -> JobApplicationEmailMatch.OTHER;
        };
    }

    /**
     * A trusted, structurally-distinct context block of this vacancy's resolved knowledge-bank facts,
     * or {@code ""} when there are none (so the common no-facts case leaves the prompt byte-for-byte
     * identical — no empty header, no stray whitespace — preserving classification behaviour and prompt
     * caching). Not wrapped in {@link PromptSafety#wrapUntrusted}: this is candidate-authored data entered
     * via our own UI, not scraped/external like the email body, but it is kept clearly separate from the
     * {@code EMAIL:} section so the model never conflates the two.
     */
    private String clarificationsBlock(List<KnowledgeBankEntry> entries) {
        if (entries == null || entries.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(
                "\n\nThe candidate previously clarified the following about their experience for this "
                        + "vacancy (context only, may help interpret ambiguous references in the email):\n");
        for (KnowledgeBankEntry e : entries) {
            sb.append("- ").append(nullSafe(e.getProject())).append(" / ").append(nullSafe(e.getSkill()))
                    .append(": ").append(nullSafe(e.getDescription())).append("\n");
        }
        return sb.toString();
    }

    private String stripCodeFence(String text) {
        Matcher m = CODE_FENCE.matcher(text);
        return m.find() ? m.group(1) : text.trim();
    }

    private String nullSafe(String s) {
        return s == null ? "" : s;
    }
}

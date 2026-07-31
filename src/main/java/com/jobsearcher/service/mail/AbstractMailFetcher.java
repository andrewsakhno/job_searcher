package com.jobsearcher.service.mail;

import java.time.LocalDateTime;
import java.time.LocalDate;
import java.util.List;

/**
 * Provider-agnostic base for a thin mail REST client — lists and fetches messages and returns parsed
 * {@link MailMessage} DTOs. Nothing more: no matching, classification, or persistence (that lives in
 * {@code ApplicationEmailMatchService}). Concrete subclasses (e.g. {@code GmailFetcher}) talk to one
 * provider's HTTP API directly, "no heavy SDK" — mirroring the abstract-base + concrete-impl shape of
 * {@code service/llm/}'s {@code LLMAbstractEngine} → {@code LLMGeminiEngine}/{@code LLMOllamaEngine}.
 *
 * <p>The caller supplies the OAuth access token; this hierarchy stays token-provider-agnostic.
 */
public abstract class AbstractMailFetcher {

    /**
     * A single parsed mail message — everything {@code ApplicationEmailMatchService} needs to match
     * and later classify it. {@code bodyText} is null when MIME body extraction failed (the caller
     * falls back to {@code snippet}). Provider-agnostic now that the fetcher is abstracted for
     * multiple future mail providers.
     */
    public record MailMessage(String id, String senderEmail, String senderDomain, String subject,
                              String snippet, String bodyText, LocalDateTime receivedAt) {}

    /** One page of listed ids + the provider's opaque pagination cursor for the next page (null when this was the last page). */
    public record MessagePage(List<String> ids, String nextPageToken) {}

    /**
     * Lists message ids since {@code afterDate}, paging through the provider's next-page cursor. Hard-capped
     * at {@code maxMessages} total (a runaway-scan guard). Deliberately <em>only</em> lists the ids and does
     * <strong>not</strong> fetch each message — the orchestrating caller invokes {@link #fetch} separately,
     * only for ids it hasn't already examined.
     *
     * @param accessToken a fresh bearer token
     * @param afterDate   inclusive-ish lower bound (day granularity, account timezone)
     * @param maxMessages absolute cap on message ids listed this scan
     */
    public abstract List<String> listMessageIds(String accessToken, LocalDate afterDate, int maxMessages);

    /**
     * Undated variant of {@link #listMessageIds(String, LocalDate, int)} — lists the most recent ids with no
     * date bound, paging through the next-page cursor and hard-capped at {@code maxMessages} total.
     *
     * @param accessToken a fresh bearer token
     * @param maxMessages absolute cap on message ids listed this refresh
     */
    public abstract List<String> listMessageIds(String accessToken, int maxMessages);

    /**
     * Lists exactly ONE page of message ids, passing {@code pageToken} when non-null, and returns the parsed
     * ids plus the response's next-page cursor (null when this was the last page). Unlike {@link #listMessageIds}
     * — which loops internally until a cap or the last page — this hands the pagination cursor back to the
     * caller so a background worker can drive its own page-by-page loop across many separate calls.
     */
    public abstract MessagePage listInboxPage(String accessToken, String pageToken);

    /**
     * Fetches one message with headers + snippet only (no MIME body walk/decode) for a lightweight listing
     * refresh; {@link MailMessage#bodyText()} is always null here (fetched later, on demand, via {@link #fetch}).
     * Cheaper per call than {@link #fetch} — no body to decode/strip — but still one HTTP round trip per message.
     */
    public abstract MailMessage fetchMetadata(String accessToken, String id);

    /** Fetches one full message and parses it (headers, snippet, body); returns null (logged) if the fetch/parse fails. */
    public abstract MailMessage fetch(String accessToken, String id);
}

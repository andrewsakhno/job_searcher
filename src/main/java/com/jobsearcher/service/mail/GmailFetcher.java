package com.jobsearcher.service.mail;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jsoup.Jsoup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

/**
 * Gmail implementation of {@link AbstractMailFetcher} — a thin, focused client for the Gmail REST API that
 * lists and fetches recent messages and returns parsed {@link MailMessage} DTOs. Nothing more: no matching,
 * classification, or persistence (that lives in {@code ApplicationEmailMatchService}). Uses only the shared
 * {@link RestTemplate} + Jackson with an {@code Authorization: Bearer <token>} header — the same "talk to the
 * external HTTP API directly, no heavy SDK" approach {@code GmailOAuthService} and {@code service/llm/} already
 * use for Google/Gemini.
 *
 * <p>The caller supplies the OAuth access token (minted via {@code GmailOAuthService#getAccessToken(Long)});
 * this class stays token-provider-agnostic.
 */
@Service
public class GmailFetcher extends AbstractMailFetcher {

    private static final Logger log = LoggerFactory.getLogger(GmailFetcher.class);

    private static final String LIST_URL = "https://gmail.googleapis.com/gmail/v1/users/me/messages";
    private static final String GET_URL = "https://gmail.googleapis.com/gmail/v1/users/me/messages/";

    /** Gmail's {@code after:} search operator expects {@code YYYY/MM/DD}. */
    private static final DateTimeFormatter GMAIL_DATE = DateTimeFormatter.ofPattern("yyyy/MM/dd");

    /** Per-list-page size (Gmail's max is 500; 100 keeps each response small while paging). */
    private static final int PAGE_SIZE = 100;

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public GmailFetcher(RestTemplate restTemplate) {
        this.restTemplate = restTemplate;
    }

    /**
     * Lists message ids since {@code afterDate} (Gmail query {@code after:YYYY/MM/DD -in:sent -in:chat}
     * — excludes the user's own sent mail and chats), paging through {@code nextPageToken}. Hard-capped
     * at {@code maxMessages} total (a runaway-scan guard). Deliberately <em>only</em> lists the ids and
     * does <strong>not</strong> fetch each message — the orchestrating {@code ApplicationEmailMatchService}
     * calls {@link #fetch} separately, only for ids it hasn't already examined (see its seen-messages skip
     * flow), so a message seen on a prior scan never costs a {@code format=full} fetch.
     *
     * @param accessToken a fresh Gmail bearer token
     * @param afterDate   inclusive-ish lower bound (day granularity, account timezone); caller subtracts
     *                    a safety day for timezone edges
     * @param maxMessages absolute cap on message ids listed this scan
     */
    @Override
    public List<String> listMessageIds(String accessToken, LocalDate afterDate, int maxMessages) {
        String query = Optional.ofNullable(afterDate)
                .map(date -> "after:" + date.format(GMAIL_DATE) + " -in:sent -in:chat")
                .orElse("");

        List<String> ids = pageMessageIds(accessToken, query, maxMessages);
        log.info("Gmail scan: query='{}' → {} message ids listed", query, ids.size());
        return ids;
    }

    /**
     * Undated variant of {@link #listMessageIds(String, LocalDate, int)} for {@code GmailInboxSyncService}'s
     * plain listing refresh — lists ids with query {@code -in:sent -in:chat} (excludes the user's own sent
     * mail and chats, but with <em>no</em> {@code after:} date bound), paging through {@code nextPageToken}
     * and hard-capped at {@code maxMessages} total. Same as the dated overload minus the date term.
     *
     * @param accessToken a fresh Gmail bearer token
     * @param maxMessages absolute cap on message ids listed this refresh
     */
    @Override
    public List<String> listMessageIds(String accessToken, int maxMessages) {
        String query = "-in:sent -in:chat";
        List<String> ids = pageMessageIds(accessToken, query, maxMessages);
        log.info("Gmail scan: query='{}' → {} message ids listed", query, ids.size());
        return ids;
    }

    /**
     * Pages the list endpoint collecting message ids, stopping at {@code maxMessages} or the last page.
     *
     * <p>The {@code q} value is percent-encoded up front via {@link UriUtils#encodeQueryParam} and the
     * builder is finished with {@code build(true)} (components already encoded) rather than the more
     * common {@code build().encode()} idiom — the latter left a literal, unescaped space between search
     * operators (e.g. {@code "after:2026/07/17 -in:sent"}) in the final URL in practice, silently
     * truncating/mangling the query on the wire and making Gmail's search match nothing (no exception —
     * a valid-looking 200 with {@code resultSizeEstimate: 0}). Pre-encoding the value ourselves sidesteps
     * that failure mode entirely.
     */
    private List<String> pageMessageIds(String accessToken, String query, int maxMessages) {
        List<String> ids = new ArrayList<>();
        String encodedQuery = UriUtils.encodeQueryParam(query, StandardCharsets.UTF_8);
        String pageToken = null;
        do {
            UriComponentsBuilder uri = UriComponentsBuilder.fromHttpUrl(LIST_URL)
                    .queryParam("q", encodedQuery)
                    .queryParam("maxResults", PAGE_SIZE);
            if (pageToken != null) uri.queryParam("pageToken", pageToken);
            JsonNode root = getJson(accessToken, uri.build(true).toUriString());
            if (root == null) break;
            for (JsonNode m : root.path("messages")) {
                String id = m.path("id").asText("");
                if (!id.isBlank()) ids.add(id);
                if (ids.size() >= maxMessages) {
                    log.warn("Gmail scan hit the {}-message cap — older messages this window are not scanned", maxMessages);
                    return ids;
                }
            }
            pageToken = root.path("nextPageToken").asText(null);
        } while (pageToken != null && !pageToken.isBlank());
        return ids;
    }

    /**
     * Lists exactly ONE page of inbox message ids (undated query {@code -in:sent -in:chat} — same as
     * {@link #listMessageIds(String, int)}) with {@code maxResults=PAGE_SIZE}, passing {@code pageToken}
     * when non-null, and returns the parsed ids plus the response's {@code nextPageToken} (null when this
     * was the last page). Unlike {@link #pageMessageIds} — which loops internally until a {@code maxMessages}
     * cap or the last page — this hands the pagination cursor back to the caller so a background worker can
     * drive its own page-by-page loop across many separate calls (fetching/matching each page before asking
     * for the next), which is how {@code GmailInboxSyncService}'s full-mailbox backfill walks the whole
     * account without a message cap.
     *
     * <p>Uses the same safe encoding idiom as {@link #pageMessageIds} ({@link UriUtils#encodeQueryParam} +
     * {@code build(true)}) — do <strong>not</strong> reintroduce the {@code build().encode()} bug that left a
     * literal space in multi-term queries.
     */
    @Override
    public MessagePage listInboxPage(String accessToken, String pageToken) {
        String encodedQuery = UriUtils.encodeQueryParam("-in:sent -in:chat", StandardCharsets.UTF_8);
        UriComponentsBuilder uri = UriComponentsBuilder.fromHttpUrl(LIST_URL)
                .queryParam("q", encodedQuery)
                .queryParam("maxResults", PAGE_SIZE);
        if (pageToken != null && !pageToken.isBlank()) uri.queryParam("pageToken", pageToken);
        JsonNode root = getJson(accessToken, uri.build(true).toUriString());
        if (root == null) return new MessagePage(List.of(), null);
        List<String> ids = new ArrayList<>();
        for (JsonNode m : root.path("messages")) {
            String id = m.path("id").asText("");
            if (!id.isBlank()) ids.add(id);
        }
        String next = root.path("nextPageToken").asText(null);
        return new MessagePage(ids, (next == null || next.isBlank()) ? null : next);
    }

    /** Fetches one message ({@code format=full}) and parses it; returns null (logged) if the fetch/parse fails. */
    @Override
    public MailMessage fetch(String accessToken, String id) {
        try {
            JsonNode root = getJson(accessToken, GET_URL + id + "?format=full");
            if (root == null) return null;
            JsonNode payload = root.path("payload");
            String bodyText = extractBody(payload);
            return parseHeaderFields(id, root, payload, bodyText);
        } catch (Exception e) {
            log.debug("Gmail scan: failed to fetch/parse message {}: {}", id, e.getMessage());
            return null;
        }
    }

    /**
     * Fetches one message with {@code format=metadata} — headers + snippet only, no MIME body walk/decode —
     * for the lightweight {@code GmailInboxSyncService} listing refresh, which only needs sender/subject/
     * snippet to render a "Вся почта" row; {@link MailMessage#bodyText()} is always null here (fetched
     * later, on demand, via {@link #fetch}). Cheaper per call than {@link #fetch} — no body to decode/strip —
     * but still one HTTP round trip per message.
     */
    @Override
    public MailMessage fetchMetadata(String accessToken, String id) {
        try {
            JsonNode root = getJson(accessToken, GET_URL + id
                    + "?format=metadata&metadataHeaders=From&metadataHeaders=Subject");
            if (root == null) return null;
            return parseHeaderFields(id, root, root.path("payload"), null);
        } catch (Exception e) {
            log.debug("Gmail scan: failed to fetch/parse message metadata {}: {}", id, e.getMessage());
            return null;
        }
    }

    /** Shared header/snippet/date/sender parsing used by both {@link #fetch} and {@link #fetchMetadata}. */
    private MailMessage parseHeaderFields(String id, JsonNode root, JsonNode payload, String bodyText) {
        String from = header(payload, "From");
        String subject = header(payload, "Subject");
        String snippet = root.path("snippet").asText("");
        LocalDateTime receivedAt = parseInternalDate(root.path("internalDate").asText(null));
        String senderEmail = extractEmail(from);
        String senderDomain = extractDomain(senderEmail);
        return new MailMessage(id, senderEmail, senderDomain, subject, snippet, bodyText, receivedAt);
    }

    /** Case-insensitive header lookup over {@code payload.headers[]}. */
    private String header(JsonNode payload, String name) {
        for (JsonNode h : payload.path("headers")) {
            if (name.equalsIgnoreCase(h.path("name").asText(""))) {
                return h.path("value").asText("");
            }
        }
        return "";
    }

    /** Epoch-millis string → local datetime (account/server timezone). */
    private LocalDateTime parseInternalDate(String internalDate) {
        if (internalDate == null || internalDate.isBlank()) return null;
        try {
            return LocalDateTime.ofInstant(Instant.ofEpochMilli(Long.parseLong(internalDate)), ZoneId.systemDefault());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Walks the MIME tree for a plain-text body, preferring {@code text/plain} and falling back to a
     * tag-stripped {@code text/html} part; returns null if nothing usable is found (caller uses the
     * snippet instead). Never throws — best-effort, since {@code snippet} alone is enough to classify.
     */
    private String extractBody(JsonNode payload) {
        try {
            String plain = findPart(payload, "text/plain");
            if (plain != null && !plain.isBlank()) return plain;
            String html = findPart(payload, "text/html");
            if (html != null && !html.isBlank()) return Jsoup.parse(html).text();
            return null;
        } catch (Exception e) {
            log.debug("Gmail scan: body extraction failed: {}", e.getMessage());
            return null;
        }
    }

    /** Recursively searches {@code payload}/its {@code parts[]} for the first part of {@code mimeType} with decodable data. */
    private String findPart(JsonNode node, String mimeType) {
        if (node == null || node.isMissingNode()) return null;
        if (mimeType.equalsIgnoreCase(node.path("mimeType").asText(""))) {
            String data = node.path("body").path("data").asText("");
            if (!data.isBlank()) return decodeBase64Url(data);
        }
        for (JsonNode part : node.path("parts")) {
            String found = findPart(part, mimeType);
            if (found != null) return found;
        }
        return null;
    }

    private String decodeBase64Url(String data) {
        return new String(Base64.getUrlDecoder().decode(data), StandardCharsets.UTF_8);
    }

    /**
     * Pulls the bare email address out of a {@code From} header, which is typically
     * {@code "Display Name" <email@domain.com>} or just {@code email@domain.com}.
     */
    private String extractEmail(String from) {
        if (from == null || from.isBlank()) return "";
        int lt = from.indexOf('<');
        int gt = from.indexOf('>');
        String email = (lt >= 0 && gt > lt) ? from.substring(lt + 1, gt) : from;
        return email.trim().toLowerCase();
    }

    /** The domain part of an email address (everything after {@code @}); empty when absent. */
    private String extractDomain(String email) {
        int at = email.indexOf('@');
        return at >= 0 && at < email.length() - 1 ? email.substring(at + 1).trim() : "";
    }

    /** GETs a Gmail API URL with the bearer token and parses the JSON body; null on a non-2xx/empty response. */
    private JsonNode getJson(String accessToken, String url) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(accessToken);
        ResponseEntity<String> resp = restTemplate.exchange(url, HttpMethod.GET, new HttpEntity<>(headers), String.class);
        try {
            String body = resp.getBody();
            return body == null ? null : objectMapper.readTree(body);
        } catch (Exception e) {
            log.debug("Gmail API: unparseable response from {}: {}", url, e.getMessage());
            return null;
        }
    }
}

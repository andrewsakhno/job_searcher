package com.jobsearcher.scraper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.net.URI;

/**
 * Browser-like GET helper shared by scrapers: sends a desktop User-Agent, logs non-2xx/failures
 * under the calling scraper's name and returns {@code null} instead of throwing, so a single
 * broken page never aborts a whole scrape run.
 */
@Component
public class ScraperHttpClient {

    private static final Logger log = LoggerFactory.getLogger(ScraperHttpClient.class);
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;

    public ScraperHttpClient(RestTemplate restTemplate, ObjectMapper objectMapper) {
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
    }

    public String getHtml(String scraperName, String url) {
        return get(scraperName, url, MediaType.TEXT_HTML_VALUE);
    }

    public JsonNode getJson(String scraperName, String url) {
        String body = get(scraperName, url, MediaType.APPLICATION_JSON_VALUE);
        if (body == null) return null;
        try {
            return objectMapper.readTree(body);
        } catch (Exception e) {
            log.error("{}: invalid JSON from [{}]", scraperName, url, e);
            return null;
        }
    }

    private String get(String scraperName, String url, String accept) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.set(HttpHeaders.USER_AGENT, USER_AGENT);
            headers.set(HttpHeaders.ACCEPT, accept);

            // URI.create: configured URLs are already percent-encoded (e.g. "%5B%5D"); the String
            // overload would treat them as templates and double-encode them into "%255B".
            ResponseEntity<String> resp = restTemplate.exchange(
                    URI.create(url), HttpMethod.GET, new HttpEntity<>(headers), String.class);

            if (!resp.getStatusCode().is2xxSuccessful() || resp.getBody() == null) {
                log.warn("{}: HTTP {} for [{}]", scraperName, resp.getStatusCode(), url);
                return null;
            }
            return resp.getBody();

        } catch (Exception e) {
            log.error("{}: failed to fetch [{}]", scraperName, url, e);
            return null;
        }
    }
}

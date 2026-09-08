package com.jobsearcher.scraper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

/**
 * Extracts a schema.org {@code JobPosting} block out of a job detail page's
 * {@code <script type="application/ld+json">} tags. Shared by scrapers whose site has no public
 * API but server-renders structured data on individual job pages for SEO (Dynamite Jobs, Flexa).
 */
final class JsonLdJobPosting {

    private JsonLdJobPosting() {}

    static JsonNode extract(Document doc, ObjectMapper objectMapper) {
        Elements scripts = doc.select("script[type=application/ld+json]");
        for (Element script : scripts) {
            String json = script.data();
            if (json.isBlank()) json = script.html();
            if (json.isBlank()) continue;
            try {
                JsonNode node = objectMapper.readTree(json);
                if ("JobPosting".equalsIgnoreCase(node.path("@type").asText(""))) return node;
            } catch (Exception ignored) {
                // not a valid/relevant JSON-LD block — try the next script tag
            }
        }
        return null;
    }
}

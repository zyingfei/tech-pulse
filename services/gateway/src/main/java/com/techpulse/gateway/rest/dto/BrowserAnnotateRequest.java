package com.techpulse.gateway.rest.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record BrowserAnnotateRequest(
        PageSnapshot snapshot, String visitorId, String sessionId, String tabSessionId) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PageSnapshot(
            String url,
            String canonicalUrl,
            String domain,
            String title,
            String visibleText,
            List<PageHeading> headings,
            List<PageLink> links,
            String selectedText,
            String contentHash,
            SnapshotExtractionMeta extractionMeta) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PageHeading(int level, String text) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PageLink(String href, String text) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SnapshotExtractionMeta(
            int visibleTextLength,
            int selectedTextLength,
            int headingsCollected,
            int linksCollected,
            boolean visibleTextTruncated,
            boolean selectedTextTruncated,
            boolean headingsTruncated,
            boolean linksTruncated) {}
}

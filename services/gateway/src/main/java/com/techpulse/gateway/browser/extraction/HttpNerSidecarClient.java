package com.techpulse.gateway.browser.extraction;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.techpulse.gateway.browser.BrowserFacadeProperties.NerSidecarProperties;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class HttpNerSidecarClient implements NerSidecarClient {
    private static final int DEFAULT_CHUNK_CHARS = 1500;
    private static final int DEFAULT_CHUNK_OVERLAP = 200;
    private static final int DEFAULT_MAX_CHUNKS = 40;

    private final NerSidecarProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public HttpNerSidecarClient(NerSidecarProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient =
                HttpClient.newBuilder()
                        .connectTimeout(Duration.ofMillis(properties.timeoutMs()))
                        .build();
    }

    @Override
    public SpanResponse findSpans(String text, List<String> labels) {
        if (properties.baseUrl().isBlank() || text == null || text.isBlank()) {
            return new SpanResponse(List.of(), false);
        }

        SidecarRequest requestBody =
                new SidecarRequest(
                        text,
                        labels == null ? List.of() : labels,
                        properties.minSpanScore(),
                        DEFAULT_CHUNK_CHARS,
                        DEFAULT_CHUNK_OVERLAP,
                        DEFAULT_MAX_CHUNKS);
        try {
            HttpRequest request =
                    HttpRequest.newBuilder(sidecarUri())
                            .header("Content-Type", "application/json")
                            .timeout(Duration.ofMillis(properties.timeoutMs()))
                            .POST(
                                    HttpRequest.BodyPublishers.ofString(
                                            objectMapper.writeValueAsString(requestBody)))
                            .build();
            HttpResponse<String> response =
                    httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException(
                        "ner sidecar returned HTTP " + response.statusCode());
            }
            SidecarResponse payload =
                    objectMapper.readValue(response.body(), SidecarResponse.class);
            List<SpanHit> spans =
                    payload.spans() == null
                            ? List.of()
                            : payload.spans().stream()
                                    .map(
                                            span ->
                                                    new SpanHit(
                                                            span.text(),
                                                            span.label(),
                                                            span.score(),
                                                            span.charStart(),
                                                            span.charEnd()))
                                    .toList();
            boolean degraded = payload.stats() != null && payload.stats().degraded();
            return new SpanResponse(spans, degraded);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("ner sidecar request interrupted", e);
        }
    }

    private URI sidecarUri() {
        String baseUrl = properties.baseUrl();
        if (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        }
        return URI.create(baseUrl + "/v1/spans");
    }

    private record SidecarRequest(
            String text,
            List<String> labels,
            double threshold,
            @JsonProperty("chunk_chars") int chunkChars,
            @JsonProperty("chunk_overlap") int chunkOverlap,
            @JsonProperty("max_chunks") int maxChunks) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record SidecarResponse(List<SidecarSpan> spans, SidecarStats stats) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record SidecarSpan(
            String text,
            String label,
            double score,
            @JsonProperty("char_start") int charStart,
            @JsonProperty("char_end") int charEnd) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record SidecarStats(boolean degraded) {}
}

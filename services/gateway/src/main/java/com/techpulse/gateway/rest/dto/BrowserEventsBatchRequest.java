package com.techpulse.gateway.rest.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;
import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
public record BrowserEventsBatchRequest(List<BrowserEventEnvelope> events) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BrowserEventEnvelope(
            String eventId,
            String type,
            String occurredAt,
            String visitorId,
            String sessionId,
            String tabSessionId,
            Integer tabId,
            String pageUrl,
            Map<String, Object> payload,
            String requestId) {}
}

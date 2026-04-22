package com.techpulse.gateway.rest.dto;

import java.util.List;

public record BrowserEventsBatchResponse(int accepted, List<RejectedEvent> rejected) {
    public record RejectedEvent(String eventId, String reason) {}
}

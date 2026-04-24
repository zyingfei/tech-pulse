package com.techpulse.gateway.browser.linking;

import java.util.List;

public record Candidate(
        String entityId, String label, float score, Decision decision, List<String> reasonCodes) {
    public enum Decision {
        LINKED,
        UNLINKED
    }
}

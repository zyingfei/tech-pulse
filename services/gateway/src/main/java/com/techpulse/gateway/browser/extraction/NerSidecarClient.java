package com.techpulse.gateway.browser.extraction;

import java.util.List;

public interface NerSidecarClient {
    SpanResponse findSpans(String text, List<String> labels);

    record SpanResponse(List<SpanHit> spans, boolean degraded) {
        public SpanResponse {
            spans = spans == null ? List.of() : List.copyOf(spans);
        }
    }

    record SpanHit(String text, String label, double score, int charStart, int charEnd) {}
}

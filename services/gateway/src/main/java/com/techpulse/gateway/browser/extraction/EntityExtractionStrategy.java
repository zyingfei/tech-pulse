package com.techpulse.gateway.browser.extraction;

import com.techpulse.gateway.rest.dto.BrowserAnnotateRequest;
import com.techpulse.proto.common.RequestContext;
import java.util.List;

public interface EntityExtractionStrategy {
    List<ExtractionCandidate> extract(
            BrowserAnnotateRequest.PageSnapshot snapshot, RequestContext context);

    record ExtractionCandidate(String entityId, double score, List<SignalSource> provenance) {}

    record SignalSource(String kind, double score) {}
}

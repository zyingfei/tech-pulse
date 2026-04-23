package com.techpulse.gateway.browser.extraction;

import com.techpulse.gateway.rest.dto.BrowserAnnotateRequest;
import com.techpulse.proto.common.RequestContext;
import java.util.List;

public interface EntityExtractionStrategy {
    List<ExtractionCandidate> extract(
            BrowserAnnotateRequest.PageSnapshot snapshot, RequestContext context);

    record ExtractionCandidate(String entityId, double score, List<SignalSource> provenance) {}

    record SignalSource(String kind, double score, int mentionCount, int distinctSentenceCount) {
        public SignalSource(String kind, double score) {
            this(kind, score, 1, 1);
        }

        public SignalSource {
            mentionCount = Math.max(1, mentionCount);
            distinctSentenceCount = Math.max(1, distinctSentenceCount);
        }

        public static SignalSource of(String kind, double score) {
            return new SignalSource(kind, score);
        }

        public static SignalSource withMentions(
                String kind, double score, int mentionCount, int distinctSentenceCount) {
            return new SignalSource(kind, score, mentionCount, distinctSentenceCount);
        }
    }
}

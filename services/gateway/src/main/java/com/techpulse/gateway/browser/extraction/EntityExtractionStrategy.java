package com.techpulse.gateway.browser.extraction;

import com.techpulse.gateway.rest.dto.BrowserAnnotateRequest;
import com.techpulse.proto.common.RequestContext;
import java.util.List;

public interface EntityExtractionStrategy {
    List<ExtractionCandidate> extract(
            BrowserAnnotateRequest.PageSnapshot snapshot, RequestContext context);

    record ExtractionCandidate(String entityId, double score, List<SignalSource> provenance) {}

    // Known kinds today:
    // meili_title, meili_heading, meili_selection, meili_body, meili_url, meili_link,
    // ac_title, ac_heading, ac_selection, ac_body,
    // token_frequency_alias,
    // gliner_span, // Phase-3 of roadmap, PR 3
    // dense_text, // Phase-5 of roadmap, PR 5
    // url_parser // future
    // Keep this as a String for forward compatibility with new candidate channels.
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

package com.techpulse.gateway.browser.linking;

import java.util.List;

public record Mention(
        String surface,
        String zone,
        int spanStart,
        int spanEnd,
        String context,
        List<Candidate> candidates) {}

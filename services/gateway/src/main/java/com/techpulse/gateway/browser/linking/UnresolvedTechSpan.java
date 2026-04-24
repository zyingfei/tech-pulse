package com.techpulse.gateway.browser.linking;

import java.util.List;

public record UnresolvedTechSpan(
        String surface, int spanStart, int spanEnd, List<String> evidence) {}

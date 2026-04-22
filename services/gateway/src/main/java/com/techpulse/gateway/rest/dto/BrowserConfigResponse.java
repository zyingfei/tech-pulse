package com.techpulse.gateway.rest.dto;

import java.util.List;

public record BrowserConfigResponse(
        String backendBaseUrl,
        List<String> backendHostPatterns,
        List<String> userExcludedDomains,
        ExtractionDefaults extractionDefaults,
        BrowserFeatures features) {
    public record ExtractionDefaults(
            int visibleTextMaxChars,
            int selectedTextMaxChars,
            int headingsMaxCount,
            int linksMaxCount) {}

    public record BrowserFeatures(boolean debug) {}
}

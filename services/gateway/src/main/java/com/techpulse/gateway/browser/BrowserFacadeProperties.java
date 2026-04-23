package com.techpulse.gateway.browser;

import java.util.Arrays;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class BrowserFacadeProperties {
    private final int visibleTextMaxChars;
    private final int selectedTextMaxChars;
    private final int headingsMaxCount;
    private final int linksMaxCount;
    private final int eventBatchMaxSize;
    private final int pageEntityLimit;
    private final int relatedPerEntityLimit;
    private final int bridgeSuggestionLimit;
    private final int searchLinkLimit;
    private final int searchResultLimit;
    private final int aliasCandidateLimit;
    private final int aliasPreviewChars;
    private final boolean debug;
    private final String frontendBaseUrl;
    private final List<String> userExcludedDomains;
    private final boolean requestIdRequired;

    public BrowserFacadeProperties(
            @Value("${techpulse.browser.extraction-defaults.visible-text-max-chars}")
                    int visibleTextMaxChars,
            @Value("${techpulse.browser.extraction-defaults.selected-text-max-chars}")
                    int selectedTextMaxChars,
            @Value("${techpulse.browser.extraction-defaults.headings-max-count}")
                    int headingsMaxCount,
            @Value("${techpulse.browser.extraction-defaults.links-max-count}")
                    int linksMaxCount,
            @Value("${techpulse.browser.event-batch-max-size}") int eventBatchMaxSize,
            @Value("${techpulse.browser.page-entity-limit}") int pageEntityLimit,
            @Value("${techpulse.browser.related-per-entity-limit}") int relatedPerEntityLimit,
            @Value("${techpulse.browser.bridge-suggestion-limit}") int bridgeSuggestionLimit,
            @Value("${techpulse.browser.search-link-limit}") int searchLinkLimit,
            @Value("${techpulse.browser.search-result-limit}") int searchResultLimit,
            @Value("${techpulse.browser.alias-candidate-limit}") int aliasCandidateLimit,
            @Value("${techpulse.browser.alias-preview-chars}") int aliasPreviewChars,
            @Value("${techpulse.browser.features.debug}") boolean debug,
            @Value("${techpulse.browser.frontend-base-url:}") String frontendBaseUrl,
            @Value("${techpulse.browser.user-excluded-domains:}") String userExcludedDomainsCsv,
            @Value("${techpulse.browser.events.request-id-required:false}") boolean requestIdRequired) {
        this.visibleTextMaxChars = visibleTextMaxChars;
        this.selectedTextMaxChars = selectedTextMaxChars;
        this.headingsMaxCount = headingsMaxCount;
        this.linksMaxCount = linksMaxCount;
        this.eventBatchMaxSize = eventBatchMaxSize;
        this.pageEntityLimit = pageEntityLimit;
        this.relatedPerEntityLimit = relatedPerEntityLimit;
        this.bridgeSuggestionLimit = bridgeSuggestionLimit;
        this.searchLinkLimit = searchLinkLimit;
        this.searchResultLimit = searchResultLimit;
        this.aliasCandidateLimit = aliasCandidateLimit;
        this.aliasPreviewChars = aliasPreviewChars;
        this.debug = debug;
        this.frontendBaseUrl = frontendBaseUrl == null ? "" : frontendBaseUrl.trim();
        this.userExcludedDomains = parseCsv(userExcludedDomainsCsv);
        this.requestIdRequired = requestIdRequired;
    }

    public int visibleTextMaxChars() {
        return visibleTextMaxChars;
    }

    public int selectedTextMaxChars() {
        return selectedTextMaxChars;
    }

    public int headingsMaxCount() {
        return headingsMaxCount;
    }

    public int linksMaxCount() {
        return linksMaxCount;
    }

    public int eventBatchMaxSize() {
        return eventBatchMaxSize;
    }

    public int pageEntityLimit() {
        return pageEntityLimit;
    }

    public int relatedPerEntityLimit() {
        return relatedPerEntityLimit;
    }

    public int bridgeSuggestionLimit() {
        return bridgeSuggestionLimit;
    }

    public int searchLinkLimit() {
        return searchLinkLimit;
    }

    public int searchResultLimit() {
        return searchResultLimit;
    }

    public int aliasCandidateLimit() {
        return aliasCandidateLimit;
    }

    public int aliasPreviewChars() {
        return aliasPreviewChars;
    }

    public boolean debug() {
        return debug;
    }

    public String frontendBaseUrl() {
        return frontendBaseUrl;
    }

    public List<String> userExcludedDomains() {
        return userExcludedDomains;
    }

    public boolean requestIdRequired() {
        return requestIdRequired;
    }

    private static List<String> parseCsv(String csv) {
        return Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .toList();
    }
}

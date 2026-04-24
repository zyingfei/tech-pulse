package com.techpulse.gateway.browser;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.stereotype.Component;

@Component
public class BrowserFacadeProperties {
    private static final List<String> DEFAULT_NER_SIDECAR_LABELS =
            List.of(
                    "software tool",
                    "cloud platform",
                    "container technology",
                    "programming language",
                    "database",
                    "infrastructure tool");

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
    private final String extractionStrategy;
    private final String meiliUrl;
    private final String meiliMasterKey;
    private final String meiliIndexName;
    private final int meiliTimeoutMs;
    private final int meiliPerSignalLimit;
    private final int acDictionaryRefreshSeconds;
    private final int acMinTermChars;
    private final boolean aliasGovernanceEnabled;
    private final boolean debug;
    private final String frontendBaseUrl;
    private final List<String> userExcludedDomains;
    private final boolean requestIdRequired;
    private final double coOccurrenceBoost;
    private final boolean rankingShadowEnabled;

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
            @Value("${techpulse.browser.extraction.strategy:meili_ac}") String extractionStrategy,
            @Value("${techpulse.browser.meili.url:${MEILI_URL:http://meilisearch:7700}}") String meiliUrl,
            @Value("${techpulse.browser.meili.master-key:${MEILI_MASTER_KEY:}}")
                    String meiliMasterKey,
            @Value("${techpulse.browser.meili.index-name:technologies}") String meiliIndexName,
            @Value("${techpulse.browser.meili.timeout-ms:500}") int meiliTimeoutMs,
            @Value("${techpulse.browser.meili.per-signal-limit:10}") int meiliPerSignalLimit,
            @Value("${techpulse.browser.ac.dictionary-refresh-seconds:3600}")
                    int acDictionaryRefreshSeconds,
            @Value("${techpulse.browser.ac.min-term-chars:3}") int acMinTermChars,
            @Value("${techpulse.browser.ac.alias-governance-enabled:true}")
                    @DefaultValue("true")
                    boolean aliasGovernanceEnabled,
            @Value("${techpulse.browser.features.debug}") boolean debug,
            @Value("${techpulse.browser.frontend-base-url:}") String frontendBaseUrl,
            @Value("${techpulse.browser.user-excluded-domains:}") String userExcludedDomainsCsv,
            @Value("${techpulse.browser.events.request-id-required:false}") boolean requestIdRequired,
            @Value("${techpulse.browser.graph.co-occurrence-boost:1.5}") double coOccurrenceBoost,
            @Value("${techpulse.browser.ranking.shadow.enabled:false}") boolean rankingShadowEnabled) {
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
        this.extractionStrategy = extractionStrategy;
        this.meiliUrl = meiliUrl;
        this.meiliMasterKey = meiliMasterKey;
        this.meiliIndexName = meiliIndexName;
        this.meiliTimeoutMs = meiliTimeoutMs;
        this.meiliPerSignalLimit = meiliPerSignalLimit;
        this.acDictionaryRefreshSeconds = acDictionaryRefreshSeconds;
        this.acMinTermChars = acMinTermChars;
        this.aliasGovernanceEnabled = aliasGovernanceEnabled;
        this.debug = debug;
        this.frontendBaseUrl = frontendBaseUrl == null ? "" : frontendBaseUrl.trim();
        this.userExcludedDomains = parseCsv(userExcludedDomainsCsv);
        this.requestIdRequired = requestIdRequired;
        this.coOccurrenceBoost = coOccurrenceBoost;
        this.rankingShadowEnabled = rankingShadowEnabled;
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

    public String extractionStrategy() {
        return extractionStrategy;
    }

    public String meiliUrl() {
        return meiliUrl;
    }

    public String meiliMasterKey() {
        return meiliMasterKey;
    }

    public String meiliIndexName() {
        return meiliIndexName;
    }

    public int meiliTimeoutMs() {
        return meiliTimeoutMs;
    }

    public int meiliPerSignalLimit() {
        return meiliPerSignalLimit;
    }

    public int acDictionaryRefreshSeconds() {
        return acDictionaryRefreshSeconds;
    }

    public int acMinTermChars() {
        return acMinTermChars;
    }

    public boolean aliasGovernanceEnabled() {
        return aliasGovernanceEnabled;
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

    public double coOccurrenceBoost() {
        return coOccurrenceBoost;
    }

    public boolean rankingShadowEnabled() {
        return rankingShadowEnabled;
    }

    private static List<String> parseCsv(String csv) {
        return Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .toList();
    }

    @ConfigurationProperties(prefix = "techpulse.browser.corroboration")
    public record CorroborationProperties(
            @DefaultValue("1.0") double zoneDiversityWeight,
            @DefaultValue("0.2") double qualityScoreFloor,
            @DefaultValue("0.25") double singleMentionBodyPenalty,
            @DefaultValue("1") int minZoneDiversityForBodyOnly,
            @DefaultValue(
                            "meili_title,ac_title,meili_heading,ac_heading,meili_selection,ac_selection")
                    Set<String> anchorZones,
            @DefaultValue("meili_body,ac_body,token_frequency_alias,gliner_span")
                    Set<String> bodyOnlyKinds,
            @DefaultValue("true") boolean enabled) {
        public CorroborationProperties {
            anchorZones = Set.copyOf(anchorZones == null ? Set.of() : anchorZones);
            bodyOnlyKinds = Set.copyOf(bodyOnlyKinds == null ? Set.of() : bodyOnlyKinds);
        }
    }

    @ConfigurationProperties(prefix = "techpulse.browser.linking")
    public record LinkingProperties(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("0.55") double linkScoreFloor,
            @DefaultValue("0.45") double linkScoreCeiling,
            @DefaultValue("0.50") double anchorConfidenceFloor,
            @DefaultValue("0.65") double anchorConfidenceFloorBodyOnly,
            @DefaultValue("5") int topKCandidatesPerMention) {}

    @ConfigurationProperties(prefix = "techpulse.browser.topic-fit")
    public record TopicFitProperties(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("0.5") double minConfidentScore,
            @DefaultValue("0.35") double topicFitThreshold,
            @DefaultValue("150") int timeoutMs,
            @DefaultValue("4000") int pageTextCharBudget,
            @DefaultValue("0.7") double rescueCeiling) {}

    @ConfigurationProperties(prefix = "techpulse.browser.dense-retrieval")
    public record DenseRetrievalProperties(
            @DefaultValue("false") boolean active,
            @DefaultValue("0.35") double minSimilarity,
            @DefaultValue("25") int topK,
            @DefaultValue("250") int timeoutMs,
            @DefaultValue("4000") int pageTextCharBudget) {}

    @ConfigurationProperties(prefix = "techpulse.browser.bridge-surface")
    public record BridgeSurfaceProperties(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("0.0") float qualityScoreFloor,
            @DefaultValue("0.8") float maxAmbiguityScore,
            @DefaultValue({"common_word", "generated"}) Set<String> excludedAliasKinds,
            @DefaultValue({"never_surface", "debug_only", "title_heading_only"})
                    Set<String> excludedMatchPolicies) {
        public BridgeSurfaceProperties {
            excludedAliasKinds =
                    Set.copyOf(excludedAliasKinds == null ? Set.of() : excludedAliasKinds);
            excludedMatchPolicies =
                    Set.copyOf(excludedMatchPolicies == null ? Set.of() : excludedMatchPolicies);
        }
    }

    @ConfigurationProperties(prefix = "techpulse.browser.ner-sidecar")
    public record NerSidecarProperties(
            @DefaultValue("false") boolean active,
            @DefaultValue("") String baseUrl,
            @DefaultValue("500") int timeoutMs,
            @DefaultValue("4000") int pageTextCharBudget,
            @DefaultValue("0.3") double minSpanScore,
            @DefaultValue({
                "software tool",
                "cloud platform",
                "container technology",
                "programming language",
                "database",
                "infrastructure tool"
            })
                    List<String> labels) {
        public NerSidecarProperties {
            labels = List.copyOf(labels == null ? DEFAULT_NER_SIDECAR_LABELS : labels);
        }
    }
}

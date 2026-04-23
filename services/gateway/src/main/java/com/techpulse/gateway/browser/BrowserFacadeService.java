package com.techpulse.gateway.browser;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.techpulse.gateway.config.RequestContextFactory;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.gateway.rest.dto.BrowserAnnotateRequest;
import com.techpulse.gateway.rest.dto.BrowserAnnotationResponse;
import com.techpulse.gateway.rest.dto.BrowserConfigResponse;
import com.techpulse.gateway.rest.dto.BrowserEventsBatchRequest;
import com.techpulse.gateway.rest.dto.BrowserEventsBatchResponse;
import com.techpulse.proto.catalog.BatchEntityResponse;
import com.techpulse.proto.catalog.BatchGetEntitiesRequest;
import com.techpulse.proto.catalog.CatalogServiceGrpc;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.ResolveAliasRequest;
import com.techpulse.proto.catalog.ResolveAliasResponse;
import com.techpulse.proto.catalog.SearchEntitiesRequest;
import com.techpulse.proto.catalog.SearchEntitiesResponse;
import com.techpulse.proto.catalog.SearchHit;
import com.techpulse.proto.common.RequestContext;
import com.techpulse.proto.graph.Adjacency;
import com.techpulse.proto.graph.GetRelatedTechnologiesRequest;
import com.techpulse.proto.graph.GetRelatedTechnologiesResponse;
import com.techpulse.proto.recommendation.DiscoverTechnologiesRequest;
import com.techpulse.proto.recommendation.DiscoverTechnologiesResponse;
import com.techpulse.proto.recommendation.Recommendation;
import com.techpulse.proto.streaming.RecordUserEventRequest;
import com.techpulse.proto.streaming.RecordUserEventResponse;
import com.techpulse.proto.streaming.StreamingSignalServiceGrpc;
import com.techpulse.proto.streaming.UserEventEnvelope;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class BrowserFacadeService {
    private static final Logger log = LoggerFactory.getLogger(BrowserFacadeService.class);
    private static final Pattern TOKEN_PATTERN = Pattern.compile("[A-Za-z][A-Za-z0-9+#._/-]{1,39}");
    private static final Set<String> CAUSAL_EVENT_TYPES =
            Set.of(
                    "card_impression",
                    "card_click",
                    "bridge_suggestion_click",
                    "memory_recall_impression",
                    "memory_recall_click",
                    "search_link_click",
                    "dismiss_card",
                    "page_dwell_10s",
                    "page_dwell_30s",
                    "page_dwell_60s");

    private final InternalGrpcClients grpcClients;
    private final RequestContextFactory contextFactory;
    private final BrowserFacadeProperties properties;
    private final ObjectMapper objectMapper;

    public BrowserFacadeService(
            InternalGrpcClients grpcClients,
            RequestContextFactory contextFactory,
            BrowserFacadeProperties properties,
            ObjectMapper objectMapper) {
        this.grpcClients = grpcClients;
        this.contextFactory = contextFactory;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public BrowserConfigResponse getConfig() {
        return new BrowserConfigResponse(
                null,
                null,
                properties.userExcludedDomains(),
                new BrowserConfigResponse.ExtractionDefaults(
                        properties.visibleTextMaxChars(),
                        properties.selectedTextMaxChars(),
                        properties.headingsMaxCount(),
                        properties.linksMaxCount()),
                new BrowserConfigResponse.BrowserFeatures(properties.debug()));
    }

    public BrowserAnnotationResponse annotatePage(BrowserAnnotateRequest request) {
        BrowserAnnotateRequest.PageSnapshot snapshot = requireSnapshot(request);
        validateSnapshot(snapshot);
        String requestId = UUID.randomUUID().toString();

        RequestContext context =
                contextFactory.create().toBuilder()
                        .setVisitorId(nullToEmpty(request.visitorId()))
                        .setSessionId(nullToEmpty(request.sessionId()))
                        .build();

        InferenceResult inference = inferEntities(snapshot, context);
        RelatedResult related = fetchRelatedData(inference.entitiesById(), context);
        RecommendationResult recommendations =
                fetchRecommendations(snapshot, inference.entitiesById().keySet(), context);

        List<BrowserAnnotationResponse.AnnotationEntity> pageEntities =
                toPageEntities(inference.entitiesById(), inference.scores());
        List<BrowserAnnotationResponse.AnnotationAlternative> alternatives =
                toAlternatives(pageEntities, related.relatedEntitiesById(), related.alternatives());
        List<BrowserAnnotationResponse.AnnotationRelation> graphRelations =
                toGraphRelations(pageEntities, related.relatedEntitiesById(), related.graphRelations());
        List<BrowserAnnotationResponse.AnnotationBridgeSuggestion> bridgeSuggestions =
                toBridgeSuggestions(
                        inference.entitiesById().keySet(),
                        recommendations.recommendationResponse(),
                        recommendations.entitiesById());
        List<BrowserAnnotationResponse.Recommendation> recommendationCards =
                toRecommendations(recommendations);
        List<BrowserAnnotationResponse.AnnotationSearchLink> searchLinks = buildSearchLinks(pageEntities);

        String headStatus =
                determineHeadStatus(snapshot, pageEntities, related.degraded(), recommendations.degraded());
        String generatedAt =
                OffsetDateTime.now(ZoneOffset.UTC).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);

        return new BrowserAnnotationResponse(
                headStatus,
                pageEntities,
                alternatives,
                graphRelations,
                bridgeSuggestions,
                List.of(),
                searchLinks,
                recommendationCards,
                new BrowserAnnotationResponse.Metadata(
                        requestId,
                        generatedAt,
                        "browser_sidepanel",
                        "browser_ranker",
                        recommendations.degraded()
                                ? null
                                : blankToNull(
                                        recommendations.recommendationResponse().getActiveModelVersion()),
                        recommendations.degraded()));
    }

    public BrowserEventsBatchResponse ingestEvents(BrowserEventsBatchRequest request) {
        List<BrowserEventsBatchRequest.BrowserEventEnvelope> events =
                request == null || request.events() == null ? List.of() : request.events();
        if (events.size() > properties.eventBatchMaxSize()) {
            throw new ResponseStatusException(
                    HttpStatus.PAYLOAD_TOO_LARGE,
                    "event batch exceeds max of " + properties.eventBatchMaxSize());
        }

        StreamingSignalServiceGrpc.StreamingSignalServiceBlockingStub streamingStub =
                grpcClients.getStreamingSignalServiceStub();
        int accepted = 0;
        List<BrowserEventsBatchResponse.RejectedEvent> rejected = new ArrayList<>();
        for (BrowserEventsBatchRequest.BrowserEventEnvelope event : events) {
            if (event == null || event.type() == null || event.type().isBlank()) {
                continue;
            }
            if (properties.requestIdRequired()
                    && CAUSAL_EVENT_TYPES.contains(event.type())
                    && isBlank(event.requestId())) {
                rejected.add(
                        new BrowserEventsBatchResponse.RejectedEvent(
                                event.eventId(), "requestId_required"));
                continue;
            }

            UserEventEnvelope.Builder envelope =
                    UserEventEnvelope.newBuilder()
                            .setVisitorId(nullToEmpty(event.visitorId()))
                            .setSessionId(nullToEmpty(event.sessionId()))
                            .setEventType(event.type())
                            .setEntityId(extractEntityId(event))
                            .setOccurredAt(normalizeOccurredAt(event.occurredAt()))
                            .setSchemaVersion("browser-v1")
                            .setSource("extension")
                            .setQuery("")
                            .setPayloadJson(serializePayload(event));
            if (!isBlank(event.requestId())) {
                envelope.setRequestId(event.requestId());
            }

            Integer position = extractNumericPosition(event.payload());
            if (position != null) {
                envelope.setPosition(position);
            }

            RecordUserEventResponse response =
                    streamingStub.recordUserEvent(
                            RecordUserEventRequest.newBuilder().setEvent(envelope.build()).build());
            if (!response.getStatus().isBlank()) {
                accepted++;
            } else {
                rejected.add(
                        new BrowserEventsBatchResponse.RejectedEvent(
                                event.eventId(), "downstream_rejected"));
            }
        }

        return new BrowserEventsBatchResponse(accepted, List.copyOf(rejected));
    }

    private InferenceResult inferEntities(
            BrowserAnnotateRequest.PageSnapshot snapshot, RequestContext context) {
        CatalogServiceGrpc.CatalogServiceBlockingStub catalogStub = grpcClients.getCatalogServiceStub();
        Map<String, EntityAccumulator> accumulators = new LinkedHashMap<>();
        boolean degraded = false;

        for (SearchSignal signal : buildSearchSignals(snapshot)) {
            try {
                SearchEntitiesResponse response =
                        catalogStub.searchEntities(
                                SearchEntitiesRequest.newBuilder()
                                        .setQuery(signal.query())
                                        .setLimit(properties.searchResultLimit())
                                        .setContext(context)
                                        .build());
                int rank = 0;
                for (SearchHit hit : response.getResultsList()) {
                    accumulate(accumulators, hit.getEntity(), scoreSearchHit(hit, rank));
                    rank++;
                }
            } catch (Exception e) {
                degraded = true;
                log.warn("browser annotate search fallback failed for query '{}': {}", signal.query(), e.getMessage());
            }
        }

        LinkedHashMap<String, Double> aliasCandidates = buildAliasCandidates(snapshot);
        Map<String, Double> resolvedIds = new LinkedHashMap<>();
        for (Map.Entry<String, Double> entry : aliasCandidates.entrySet()) {
            try {
                ResolveAliasResponse response =
                        catalogStub.resolveAlias(
                                ResolveAliasRequest.newBuilder()
                                        .setAlias(entry.getKey())
                                        .setContext(context)
                                        .build());
                if (response.getFound() && !response.getCanonicalId().isBlank()) {
                    resolvedIds.merge(response.getCanonicalId(), entry.getValue(), Double::sum);
                }
            } catch (Exception e) {
                degraded = true;
                log.warn("browser annotate alias fallback failed for '{}': {}", entry.getKey(), e.getMessage());
            }
        }

        Set<String> unresolvedIds = new LinkedHashSet<>();
        for (String entityId : resolvedIds.keySet()) {
            if (!accumulators.containsKey(entityId)) {
                unresolvedIds.add(entityId);
            }
        }
        if (!unresolvedIds.isEmpty()) {
            try {
                BatchEntityResponse response =
                        catalogStub.batchGetEntities(
                                BatchGetEntitiesRequest.newBuilder()
                                        .addAllIds(unresolvedIds)
                                        .setContext(context)
                                        .build());
                for (Entity entity : response.getEntitiesList()) {
                    accumulate(accumulators, entity, resolvedIds.getOrDefault(entity.getId(), 0.0d));
                }
            } catch (Exception e) {
                degraded = true;
                log.warn("browser annotate entity hydration failed: {}", e.getMessage());
            }
        }

        List<EntityAccumulator> ranked =
                accumulators.values().stream()
                        .sorted(
                                Comparator.comparingDouble(EntityAccumulator::score)
                                        .reversed()
                                        .thenComparing(
                                                accumulator -> accumulator.entity().getQualityScore(),
                                                Comparator.reverseOrder())
                                        .thenComparing(accumulator -> accumulator.entity().getId()))
                        .limit(properties.pageEntityLimit())
                        .toList();

        LinkedHashMap<String, Entity> entitiesById = new LinkedHashMap<>();
        LinkedHashMap<String, Double> scoresById = new LinkedHashMap<>();
        for (EntityAccumulator accumulator : ranked) {
            entitiesById.put(accumulator.entity().getId(), accumulator.entity());
            scoresById.put(accumulator.entity().getId(), accumulator.score());
        }
        return new InferenceResult(entitiesById, scoresById, degraded);
    }

    private RelatedResult fetchRelatedData(Map<String, Entity> pageEntities, RequestContext context) {
        if (pageEntities.isEmpty()) {
            return new RelatedResult(Map.of(), List.of(), Map.of(), false);
        }

        Map<String, Entity> pageEntitiesById = new LinkedHashMap<>(pageEntities);
        Map<String, List<AdjacencyWithSource>> alternativesBySource = new LinkedHashMap<>();
        List<AdjacencyWithSource> graphRelations = new ArrayList<>();
        Set<String> relatedIds = new LinkedHashSet<>();
        boolean degraded = false;

        for (String entityId : pageEntities.keySet()) {
            try {
                GetRelatedTechnologiesResponse response =
                        grpcClients
                                .getGraphServiceStub()
                                .getRelatedTechnologies(
                                        GetRelatedTechnologiesRequest.newBuilder()
                                                .setEntityId(entityId)
                                                .setLimit(properties.relatedPerEntityLimit())
                                                .setContext(context)
                                                .build());
                List<AdjacencyWithSource> alternatives = new ArrayList<>();
                for (Adjacency adjacency : response.getRelatedList()) {
                    String relationType = relationType(adjacency);
                    if (adjacency.getToEntityId().isBlank()) {
                        continue;
                    }
                    relatedIds.add(adjacency.getToEntityId());
                    AdjacencyWithSource withSource =
                            new AdjacencyWithSource(entityId, adjacency.getToEntityId(), relationType, adjacency.getWeight());
                    if ("alternative_to".equals(relationType)) {
                        alternatives.add(withSource);
                    } else if (!pageEntitiesById.containsKey(adjacency.getToEntityId())) {
                        graphRelations.add(withSource);
                    }
                }
                alternativesBySource.put(entityId, alternatives);
            } catch (Exception e) {
                degraded = true;
                log.warn("browser annotate graph fallback failed for '{}': {}", entityId, e.getMessage());
            }
        }

        Map<String, Entity> relatedEntitiesById = new HashMap<>(pageEntitiesById);
        if (!relatedIds.isEmpty()) {
            try {
                BatchEntityResponse response =
                        grpcClients
                                .getCatalogServiceStub()
                                .batchGetEntities(
                                        BatchGetEntitiesRequest.newBuilder()
                                                .addAllIds(relatedIds)
                                                .setContext(context)
                                                .build());
                for (Entity entity : response.getEntitiesList()) {
                    relatedEntitiesById.put(entity.getId(), entity);
                }
            } catch (Exception e) {
                degraded = true;
                log.warn("browser annotate related entity hydration failed: {}", e.getMessage());
            }
        }

        return new RelatedResult(alternativesBySource, graphRelations, relatedEntitiesById, degraded);
    }

    private RecommendationResult fetchRecommendations(
            BrowserAnnotateRequest.PageSnapshot snapshot, Set<String> pageEntityIds, RequestContext context) {
        String query = buildDiscoveryQuery(snapshot);
        if (pageEntityIds.isEmpty() && query.isBlank()) {
            return new RecommendationResult(null, Map.of(), false);
        }

        try {
            DiscoverTechnologiesResponse response =
                    grpcClients
                            .getRecommendationServiceStub()
                            .discoverTechnologies(
                                    DiscoverTechnologiesRequest.newBuilder()
                                            .setQuery(query)
                                            .addAllSeedEntityIds(pageEntityIds)
                                            .setLimit(properties.bridgeSuggestionLimit())
                                            .setSurface("browser_sidepanel")
                                            .setContext(context)
                                            .build());

            List<String> recommendationIds =
                    response.getRecommendationsList().stream()
                            .map(Recommendation::getEntityId)
                            .filter(id -> !id.isBlank())
                            .distinct()
                            .toList();

            Map<String, Entity> entitiesById = new HashMap<>();
            if (!recommendationIds.isEmpty()) {
                BatchEntityResponse entities =
                        grpcClients
                                .getCatalogServiceStub()
                                .batchGetEntities(
                                        BatchGetEntitiesRequest.newBuilder()
                                                .addAllIds(recommendationIds)
                                                .setContext(context)
                                                .build());
                for (Entity entity : entities.getEntitiesList()) {
                    entitiesById.put(entity.getId(), entity);
                }
            }

            return new RecommendationResult(response, entitiesById, false);
        } catch (Exception e) {
            log.warn("browser annotate recommendation fallback failed: {}", e.getMessage());
            return new RecommendationResult(null, Map.of(), true);
        }
    }

    private List<BrowserAnnotationResponse.AnnotationEntity> toPageEntities(
            Map<String, Entity> entitiesById, Map<String, Double> scores) {
        List<BrowserAnnotationResponse.AnnotationEntity> results = new ArrayList<>(entitiesById.size());
        for (Map.Entry<String, Entity> entry : entitiesById.entrySet()) {
            Entity entity = entry.getValue();
            results.add(
                    new BrowserAnnotationResponse.AnnotationEntity(
                            entity.getId(),
                            displayName(entity),
                            normalizeScore(scores.getOrDefault(entry.getKey(), 0.0d)),
                            entity.getDescription(),
                            "backend"));
        }
        return results;
    }

    private List<BrowserAnnotationResponse.AnnotationAlternative> toAlternatives(
            List<BrowserAnnotationResponse.AnnotationEntity> pageEntities,
            Map<String, Entity> relatedEntitiesById,
            Map<String, List<AdjacencyWithSource>> alternativesBySource) {
        Set<String> seen = new HashSet<>();
        List<BrowserAnnotationResponse.AnnotationAlternative> results = new ArrayList<>();
        for (BrowserAnnotationResponse.AnnotationEntity pageEntity : pageEntities) {
            List<AdjacencyWithSource> alternatives =
                    alternativesBySource.getOrDefault(pageEntity.id(), List.of());
            for (AdjacencyWithSource alternative : alternatives) {
                if (!seen.add(alternative.targetId())) {
                    continue;
                }
                Entity related = relatedEntitiesById.get(alternative.targetId());
                if (related == null) {
                    continue;
                }
                results.add(
                        new BrowserAnnotationResponse.AnnotationAlternative(
                                related.getId(),
                                displayName(related),
                                safe(related.getDescription()),
                                bestUrl(related)));
            }
        }
        return results;
    }

    private List<BrowserAnnotationResponse.AnnotationRelation> toGraphRelations(
            List<BrowserAnnotationResponse.AnnotationEntity> pageEntities,
            Map<String, Entity> relatedEntitiesById,
            List<AdjacencyWithSource> relations) {
        Map<String, String> pageEntityLabels =
                pageEntities.stream()
                        .collect(
                                LinkedHashMap::new,
                                (map, entity) -> map.put(entity.id(), entity.label()),
                                Map::putAll);

        List<BrowserAnnotationResponse.AnnotationRelation> results = new ArrayList<>();
        for (AdjacencyWithSource relation : relations) {
            Entity related = relatedEntitiesById.get(relation.targetId());
            if (related == null) {
                continue;
            }
            results.add(
                    new BrowserAnnotationResponse.AnnotationRelation(
                            relation.sourceId() + "|" + relation.targetId() + "|" + relation.relationType(),
                            pageEntityLabels.getOrDefault(relation.sourceId(), relation.sourceId()),
                            displayName(related),
                            relation.relationType()));
        }
        return results;
    }

    private List<BrowserAnnotationResponse.AnnotationBridgeSuggestion> toBridgeSuggestions(
            Set<String> pageEntityIds,
            DiscoverTechnologiesResponse response,
            Map<String, Entity> entitiesById) {
        if (response == null) {
            return List.of();
        }

        List<BrowserAnnotationResponse.AnnotationBridgeSuggestion> results = new ArrayList<>();
        for (Recommendation recommendation : response.getRecommendationsList()) {
            if (pageEntityIds.contains(recommendation.getEntityId())) {
                continue;
            }
            Entity entity = entitiesById.get(recommendation.getEntityId());
            if (entity == null) {
                continue;
            }
            results.add(
                    new BrowserAnnotationResponse.AnnotationBridgeSuggestion(
                            entity.getId(),
                            displayName(entity),
                            recommendation.getReasonRefsCount() > 0
                                    ? recommendation.getReasonRefs(0).getKey()
                                    : "",
                            normalizeScore(recommendation.getScore())));
        }
        return results;
    }

    private List<BrowserAnnotationResponse.Recommendation> toRecommendations(
            RecommendationResult recommendationResult) {
        if (recommendationResult.degraded() || recommendationResult.recommendationResponse() == null) {
            return List.of();
        }

        List<BrowserAnnotationResponse.Recommendation> results = new ArrayList<>();
        for (Recommendation recommendation :
                recommendationResult.recommendationResponse().getRecommendationsList().stream()
                        .limit(10)
                        .toList()) {
            Entity entity = recommendationResult.entitiesById().get(recommendation.getEntityId());
            results.add(
                    new BrowserAnnotationResponse.Recommendation(
                            recommendation.getEntityId(),
                            entity != null ? entity.getCanonicalName() : recommendation.getEntityId(),
                            recommendation.getScore(),
                            recommendation.getReasonRefsList().stream()
                                    .map(reason -> reason.getKey())
                                    .toList()));
        }
        return results;
    }

    private List<BrowserAnnotationResponse.AnnotationSearchLink> buildSearchLinks(
            List<BrowserAnnotationResponse.AnnotationEntity> pageEntities) {
        if (properties.frontendBaseUrl().isBlank()) {
            return List.of();
        }
        List<BrowserAnnotationResponse.AnnotationSearchLink> results = new ArrayList<>();
        for (BrowserAnnotationResponse.AnnotationEntity entity : pageEntities.stream()
                .limit(properties.searchLinkLimit())
                .toList()) {
            results.add(
                    new BrowserAnnotationResponse.AnnotationSearchLink(
                            "search:" + entity.id(),
                            "Search " + entity.label(),
                            frontendSearchUrl(entity.label())));
        }
        return results;
    }

    private BrowserAnnotateRequest.PageSnapshot requireSnapshot(BrowserAnnotateRequest request) {
        if (request == null || request.snapshot() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "snapshot is required");
        }
        return request.snapshot();
    }

    private void validateSnapshot(BrowserAnnotateRequest.PageSnapshot snapshot) {
        if (safe(snapshot.visibleText()).length() > properties.visibleTextMaxChars()) {
            throw new ResponseStatusException(
                    HttpStatus.PAYLOAD_TOO_LARGE,
                    "visibleText exceeds max of " + properties.visibleTextMaxChars());
        }
        if (safe(snapshot.selectedText()).length() > properties.selectedTextMaxChars()) {
            throw new ResponseStatusException(
                    HttpStatus.PAYLOAD_TOO_LARGE,
                    "selectedText exceeds max of " + properties.selectedTextMaxChars());
        }
    }

    private List<SearchSignal> buildSearchSignals(BrowserAnnotateRequest.PageSnapshot snapshot) {
        List<SearchSignal> signals = new ArrayList<>();
        addSearchSignal(signals, snapshot.selectedText());
        addSearchSignal(signals, snapshot.title());
        List<BrowserAnnotateRequest.PageHeading> headings =
                snapshot.headings() == null ? List.of() : snapshot.headings();
        for (BrowserAnnotateRequest.PageHeading heading :
                headings.stream().limit(3).toList()) {
            addSearchSignal(signals, heading.text());
        }
        String visibleSnippet = truncate(safe(snapshot.visibleText()), 240);
        addSearchSignal(signals, visibleSnippet);
        return signals;
    }

    private void addSearchSignal(List<SearchSignal> signals, String raw) {
        String query = normalizeWhitespace(raw);
        if (query.isBlank()) {
            return;
        }
        signals.add(new SearchSignal(truncate(query, 120)));
    }

    private LinkedHashMap<String, Double> buildAliasCandidates(BrowserAnnotateRequest.PageSnapshot snapshot) {
        LinkedHashMap<String, Double> candidates = new LinkedHashMap<>();
        addNgrams(candidates, snapshot.selectedText());
        addNgrams(candidates, snapshot.title());
        if (snapshot.headings() != null) {
            for (BrowserAnnotateRequest.PageHeading heading :
                    snapshot.headings().stream().limit(4).toList()) {
                addNgrams(candidates, heading.text());
            }
        }
        addVisibleTextTokens(candidates, snapshot.visibleText());

        LinkedHashMap<String, Double> limited = new LinkedHashMap<>();
        candidates.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .limit(properties.aliasCandidateLimit())
                .forEach(entry -> limited.put(entry.getKey(), entry.getValue()));
        return limited;
    }

    private void addNgrams(LinkedHashMap<String, Double> candidates, String raw) {
        List<String> tokens = tokenize(raw);
        int limit = Math.min(tokens.size(), 12);
        for (int i = 0; i < limit; i++) {
            String token = normalizeCandidate(tokens.get(i));
            if (!isCandidateToken(token)) {
                continue;
            }
            candidates.merge(token, 1.0d, Double::sum);
            if (i + 1 < limit) {
                String bigram =
                        normalizeCandidate(tokens.get(i) + " " + tokens.get(i + 1));
                if (isUsefulPhrase(bigram)) {
                    candidates.merge(bigram, 1.0d, Double::sum);
                }
            }
            if (i + 2 < limit) {
                String trigram =
                        normalizeCandidate(tokens.get(i) + " " + tokens.get(i + 1) + " " + tokens.get(i + 2));
                if (isUsefulPhrase(trigram)) {
                    candidates.merge(trigram, 1.0d, Double::sum);
                }
            }
        }
    }

    private void addVisibleTextTokens(LinkedHashMap<String, Double> candidates, String visibleText) {
        String preview = truncate(safe(visibleText), properties.aliasPreviewChars());
        Map<String, Integer> counts = new HashMap<>();
        for (String token : tokenize(preview)) {
            String normalized = normalizeCandidate(token);
            if (!isCandidateToken(normalized)) {
                continue;
            }
            counts.merge(normalized, 1, Integer::sum);
        }

        counts.entrySet().stream()
                .sorted(
                        Map.Entry.<String, Integer>comparingByValue()
                                .reversed()
                                .thenComparing(Map.Entry::getKey))
                .limit(24)
                .forEach(
                        entry ->
                                candidates.merge(
                                        entry.getKey(),
                                        (double) entry.getValue(),
                                        Double::sum));
    }

    private List<String> tokenize(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        List<String> tokens = new ArrayList<>();
        Matcher matcher = TOKEN_PATTERN.matcher(raw);
        while (matcher.find()) {
            tokens.add(matcher.group());
        }
        return tokens;
    }

    private boolean isUsefulPhrase(String phrase) {
        if (phrase.isBlank() || phrase.length() < 3) {
            return false;
        }
        return phrase.chars().anyMatch(Character::isLetter);
    }

    private boolean isCandidateToken(String token) {
        return token.length() >= 2
                && token.length() <= 40
                && token.chars().anyMatch(Character::isLetter)
                && !token.chars().allMatch(Character::isDigit);
    }

    private double scoreSearchHit(SearchHit hit, int rank) {
        double composite =
                (0.6d * hit.getLexicalScore())
                        + (0.3d * hit.getSemanticScore())
                        + (0.1d * hit.getEntity().getQualityScore());
        return composite / (1.0d + rank);
    }

    private void accumulate(Map<String, EntityAccumulator> accumulators, Entity entity, double score) {
        if (entity == null || entity.getId().isBlank() || score <= 0.0d) {
            return;
        }
        accumulators.compute(
                entity.getId(),
                (id, existing) -> {
                    if (existing == null) {
                        return new EntityAccumulator(entity, score);
                    }
                    return new EntityAccumulator(entity, existing.score() + score);
                });
    }

    private String determineHeadStatus(
            BrowserAnnotateRequest.PageSnapshot snapshot,
            List<BrowserAnnotationResponse.AnnotationEntity> pageEntities,
            boolean relatedDegraded,
            boolean recommendationDegraded) {
        boolean hasRenderableData =
                !pageEntities.isEmpty();
        boolean hasSourceText =
                !safe(snapshot.visibleText()).isBlank()
                        || !safe(snapshot.title()).isBlank()
                        || !safe(snapshot.selectedText()).isBlank();
        if (!hasSourceText) {
            return "empty";
        }
        if (!hasRenderableData) {
            if (!relatedDegraded && !recommendationDegraded) {
                return "empty";
            }
            return "partial";
        }
        if (relatedDegraded || recommendationDegraded) {
            return "partial";
        }
        return "complete";
    }

    private String buildDiscoveryQuery(BrowserAnnotateRequest.PageSnapshot snapshot) {
        String query = firstNonBlank(snapshot.selectedText(), snapshot.title());
        if (!query.isBlank()) {
            return truncate(normalizeWhitespace(query), 120);
        }
        if (snapshot.headings() != null) {
            for (BrowserAnnotateRequest.PageHeading heading : snapshot.headings()) {
                if (heading != null && heading.text() != null && !heading.text().isBlank()) {
                    return truncate(normalizeWhitespace(heading.text()), 120);
                }
            }
        }
        return "";
    }

    private String extractEntityId(BrowserEventsBatchRequest.BrowserEventEnvelope event) {
        if (event.payload() == null) {
            return "";
        }
        String explicitEntityId = payloadString(event.payload(), "entityId");
        if (!explicitEntityId.isBlank()) {
            return explicitEntityId;
        }

        String cardId = payloadString(event.payload(), "cardId");
        if (cardId.isBlank()) {
            return "";
        }
        if (cardId.startsWith("search:")) {
            return cardId.substring("search:".length());
        }
        if (cardId.contains("|")) {
            return "";
        }

        String source = payloadString(event.payload(), "source");
        if (source.isBlank()) {
            return cardId;
        }
        return switch (source) {
            case "pageEntities", "alternatives", "bridgeSuggestions", "memoryRecall" -> cardId;
            default -> "";
        };
    }

    private Integer extractNumericPosition(Map<String, Object> payload) {
        if (payload == null) {
            return null;
        }
        Object value = payload.get("position");
        if (value instanceof Number number) {
            return number.intValue();
        }
        return null;
    }

    private String payloadString(Map<String, Object> payload, String key) {
        if (payload == null) {
            return "";
        }
        Object value = payload.get(key);
        return value == null ? "" : value.toString().trim();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private String serializePayload(BrowserEventsBatchRequest.BrowserEventEnvelope event) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", event.eventId());
        payload.put("tabSessionId", event.tabSessionId());
        payload.put("tabId", event.tabId());
        payload.put("pageUrl", event.pageUrl());
        payload.put("payload", event.payload() == null ? Map.of() : event.payload());
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            log.warn("browser events payload serialization failed: {}", e.getMessage());
            return "{}";
        }
    }

    private String normalizeOccurredAt(String occurredAt) {
        if (occurredAt == null || occurredAt.isBlank()) {
            return OffsetDateTime.now().toString();
        }
        return occurredAt;
    }

    private String relationType(Adjacency adjacency) {
        if (!adjacency.getRelationRef().getKey().isBlank()) {
            return adjacency.getRelationRef().getKey();
        }
        return adjacency.getRelationType();
    }

    private String displayName(Entity entity) {
        return firstNonBlank(entity.getCanonicalName(), entity.getName(), entity.getId());
    }

    private String bestUrl(Entity entity) {
        if (!entity.getHomepageUrl().isBlank()) {
            return entity.getHomepageUrl();
        }
        if (!entity.getRepositoryUrl().isBlank()) {
            return entity.getRepositoryUrl();
        }
        return "";
    }

    private String frontendSearchUrl(String query) {
        String encodedQuery =
                java.net.URLEncoder.encode(query, java.nio.charset.StandardCharsets.UTF_8);
        String base = properties.frontendBaseUrl();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/?q=" + encodedQuery;
    }

    private double normalizeScore(double rawScore) {
        if (rawScore <= 0.0d) {
            return 0.0d;
        }
        return Math.min(0.99d, 1.0d - Math.exp(-rawScore));
    }

    private String normalizeCandidate(String value) {
        return normalizeWhitespace(value).toLowerCase(Locale.ROOT);
    }

    private String normalizeWhitespace(String value) {
        return safe(value).replaceAll("\\s+", " ").trim();
    }

    private String truncate(String value, int maxChars) {
        if (value.length() <= maxChars) {
            return value;
        }
        return value.substring(0, maxChars);
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }

    private String blankToNull(String value) {
        return isBlank(value) ? null : value;
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private record SearchSignal(String query) {}

    private record EntityAccumulator(Entity entity, double score) {}

    private record AdjacencyWithSource(
            String sourceId, String targetId, String relationType, double weight) {}

    private record InferenceResult(
            LinkedHashMap<String, Entity> entitiesById,
            LinkedHashMap<String, Double> scores,
            boolean degraded) {}

    private record RelatedResult(
            Map<String, List<AdjacencyWithSource>> alternatives,
            List<AdjacencyWithSource> graphRelations,
            Map<String, Entity> relatedEntitiesById,
            boolean degraded) {}

    private record RecommendationResult(
            DiscoverTechnologiesResponse recommendationResponse,
            Map<String, Entity> entitiesById,
            boolean degraded) {}
}

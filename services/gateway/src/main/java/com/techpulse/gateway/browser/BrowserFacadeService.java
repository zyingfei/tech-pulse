package com.techpulse.gateway.browser;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.techpulse.gateway.browser.BrowserFacadeProperties.BridgeSurfaceProperties;
import com.techpulse.gateway.browser.BrowserFacadeProperties.CorroborationProperties;
import com.techpulse.gateway.browser.BrowserFacadeProperties.DenseRetrievalProperties;
import com.techpulse.gateway.browser.BrowserFacadeProperties.LinkingProperties;
import com.techpulse.gateway.browser.BrowserFacadeProperties.NerSidecarProperties;
import com.techpulse.gateway.browser.BrowserFacadeProperties.TopicFitProperties;
import com.techpulse.gateway.browser.extraction.AliasDictionaryService;
import com.techpulse.gateway.browser.extraction.EntityExtractionStrategy;
import com.techpulse.gateway.browser.extraction.EntityExtractionStrategy.ExtractionCandidate;
import com.techpulse.gateway.browser.extraction.EntityExtractionStrategy.SignalSource;
import com.techpulse.gateway.browser.extraction.NerSidecarClient;
import com.techpulse.gateway.browser.linking.Anchor;
import com.techpulse.gateway.browser.linking.EntityLinkingResult;
import com.techpulse.gateway.browser.linking.EntityLinkingService;
import com.techpulse.gateway.browser.ranking.CandidateSet;
import com.techpulse.gateway.browser.ranking.DeterministicV1CandidateProvider;
import com.techpulse.gateway.browser.ranking.DeterministicV1FeatureExtractor;
import com.techpulse.gateway.browser.ranking.DeterministicV1PolicyGate;
import com.techpulse.gateway.browser.ranking.DeterministicV1Ranker;
import com.techpulse.gateway.browser.ranking.FeatureMap;
import com.techpulse.gateway.browser.ranking.MlLtrV0ShadowRanker;
import com.techpulse.gateway.browser.ranking.RankedCandidates;
import com.techpulse.gateway.browser.ranking.SurfaceableCards;
import com.techpulse.gateway.config.RequestContextFactory;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.gateway.rest.dto.BrowserAnnotateRequest;
import com.techpulse.gateway.rest.dto.BrowserAnnotationResponse;
import com.techpulse.gateway.rest.dto.BrowserConfigResponse;
import com.techpulse.gateway.rest.dto.BrowserEventsBatchRequest;
import com.techpulse.gateway.rest.dto.BrowserEventsBatchResponse;
import com.techpulse.proto.catalog.AliasEnrichment;
import com.techpulse.proto.catalog.BatchEntityResponse;
import com.techpulse.proto.catalog.BatchGetEntitiesRequest;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.EntitySimilarity;
import com.techpulse.proto.catalog.FindEntitiesByTextRequest;
import com.techpulse.proto.catalog.FindEntitiesByTextResponse;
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
import io.grpc.StatusRuntimeException;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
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
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class BrowserFacadeService {
    private static final Logger log = LoggerFactory.getLogger(BrowserFacadeService.class);
    private static final String DEFAULT_STRATEGY = "token_frequency";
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
    private final CorroborationProperties corroborationProperties;
    private final TopicFitProperties topicFitProperties;
    private final DenseRetrievalProperties denseRetrievalProperties;
    private final NerSidecarProperties nerSidecarProperties;
    private final BridgeSurfaceProperties bridgeSurfaceProperties;
    private final LinkingProperties linkingProperties;
    private final TopicFitService topicFitService;
    private final ObjectMapper objectMapper;
    private final Map<String, EntityExtractionStrategy> strategies;
    private final AliasDictionaryService aliasDictionaryService;
    private final NerSidecarClient nerSidecarClient;
    private final EntityLinkingService entityLinkingService;
    private final ObservationRegistry observationRegistry;

    @Autowired
    public BrowserFacadeService(
            InternalGrpcClients grpcClients,
            RequestContextFactory contextFactory,
            BrowserFacadeProperties properties,
            CorroborationProperties corroborationProperties,
            TopicFitProperties topicFitProperties,
            DenseRetrievalProperties denseRetrievalProperties,
            NerSidecarProperties nerSidecarProperties,
            BridgeSurfaceProperties bridgeSurfaceProperties,
            LinkingProperties linkingProperties,
            TopicFitService topicFitService,
            ObjectMapper objectMapper,
            Map<String, EntityExtractionStrategy> strategies,
            AliasDictionaryService aliasDictionaryService,
            NerSidecarClient nerSidecarClient,
            EntityLinkingService entityLinkingService,
            ObservationRegistry observationRegistry) {
        this.grpcClients = grpcClients;
        this.contextFactory = contextFactory;
        this.properties = properties;
        this.corroborationProperties = corroborationProperties;
        this.topicFitProperties = topicFitProperties;
        this.denseRetrievalProperties = denseRetrievalProperties;
        this.nerSidecarProperties = nerSidecarProperties;
        this.bridgeSurfaceProperties = bridgeSurfaceProperties;
        this.linkingProperties = linkingProperties;
        this.topicFitService = topicFitService;
        this.objectMapper = objectMapper;
        this.strategies = strategies;
        this.aliasDictionaryService = aliasDictionaryService;
        this.nerSidecarClient = nerSidecarClient;
        this.entityLinkingService = entityLinkingService;
        this.observationRegistry = observationRegistry;
    }

    public BrowserFacadeService(
            InternalGrpcClients grpcClients,
            RequestContextFactory contextFactory,
            BrowserFacadeProperties properties,
            CorroborationProperties corroborationProperties,
            TopicFitProperties topicFitProperties,
            DenseRetrievalProperties denseRetrievalProperties,
            NerSidecarProperties nerSidecarProperties,
            BridgeSurfaceProperties bridgeSurfaceProperties,
            TopicFitService topicFitService,
            ObjectMapper objectMapper,
            Map<String, EntityExtractionStrategy> strategies,
            AliasDictionaryService aliasDictionaryService,
            NerSidecarClient nerSidecarClient,
            ObservationRegistry observationRegistry) {
        this(
                grpcClients,
                contextFactory,
                properties,
                corroborationProperties,
                topicFitProperties,
                denseRetrievalProperties,
                nerSidecarProperties,
                bridgeSurfaceProperties,
                defaultLinkingProperties(),
                topicFitService,
                objectMapper,
                strategies,
                aliasDictionaryService,
                nerSidecarClient,
                null,
                observationRegistry);
    }

    // Test-only convenience constructor: delegates to the @Autowired one with
    // defaults for NER sidecar config / alias dictionary / sidecar client so
    // unit tests don't have to wire those when they aren't exercising the
    // sidecar path.
    public BrowserFacadeService(
            InternalGrpcClients grpcClients,
            RequestContextFactory contextFactory,
            BrowserFacadeProperties properties,
            CorroborationProperties corroborationProperties,
            TopicFitProperties topicFitProperties,
            DenseRetrievalProperties denseRetrievalProperties,
            TopicFitService topicFitService,
            ObjectMapper objectMapper,
            Map<String, EntityExtractionStrategy> strategies,
            ObservationRegistry observationRegistry) {
        this(
                grpcClients,
                contextFactory,
                properties,
                corroborationProperties,
                topicFitProperties,
                denseRetrievalProperties,
                defaultNerSidecarProperties(),
                defaultBridgeSurfaceProperties(),
                defaultLinkingProperties(),
                topicFitService,
                objectMapper,
                strategies,
                null,
                (text, labels) -> new NerSidecarClient.SpanResponse(List.of(), false),
                null,
                observationRegistry);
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
        Observation parentObs =
                Observation.createNotStarted("techpulse.browser.annotate", observationRegistry)
                        .lowCardinalityKeyValue("tp.surface", "browser_sidepanel");
        parentObs.start();
        try (Observation.Scope ignored = parentObs.openScope()) {
            BrowserAnnotateRequest.PageSnapshot snapshot = requireSnapshot(request);
            validateSnapshot(snapshot);
            String requestId = UUID.randomUUID().toString();

            RequestContext context =
                    contextFactory.create().toBuilder()
                            .setVisitorId(nullToEmpty(request.visitorId()))
                            .setSessionId(nullToEmpty(request.sessionId()))
                            .build();

            InferenceResult inference =
                    observeStage(
                            "techpulse.browser.annotate.infer_entities",
                            obs -> {
                                InferenceResult r = inferEntities(snapshot, context);
                                obs.lowCardinalityKeyValue(
                                        "tp.entity_count", String.valueOf(r.entitiesById().size()));
                                obs.lowCardinalityKeyValue(
                                        "tp.degraded", String.valueOf(r.degraded()));
                                return r;
                            });
            Set<String> pageHitEntityIds = Set.copyOf(inference.entitiesById().keySet());
            RelatedResult related =
                    observeStage(
                            "techpulse.browser.annotate.fetch_related",
                            obs -> {
                                RelatedResult r =
                                        fetchRelatedData(
                                                inference.entitiesById(),
                                                context,
                                                pageHitEntityIds);
                                obs.lowCardinalityKeyValue(
                                        "tp.degraded", String.valueOf(r.degraded()));
                                return r;
                            });
            RecommendationResult recommendations =
                    observeStage(
                            "techpulse.browser.annotate.fetch_recommendations",
                            obs -> {
                                String query = buildDiscoveryQuery(snapshot);
                                obs.lowCardinalityKeyValue(
                                        "tp.query_present", String.valueOf(!query.isBlank()));
                                RecommendationResult r =
                                        fetchRecommendations(
                                                snapshot,
                                                inference.entitiesById().keySet(),
                                                context);
                                obs.lowCardinalityKeyValue(
                                        "tp.degraded", String.valueOf(r.degraded()));
                                return r;
                            });

            BrowserAnnotationResponse response =
                    observeStage(
                            "techpulse.browser.annotate.assemble_response",
                            obs ->
                                    assembleResponse(
                                            snapshot,
                                            requestId,
                                            inference,
                                            context,
                                            pageHitEntityIds,
                                            related,
                                            recommendations,
                                            obs));

            parentObs.lowCardinalityKeyValue("tp.head_status", response.headStatus());
            parentObs.lowCardinalityKeyValue(
                    "tp.entity_count", String.valueOf(response.pageEntities().size()));
            return response;
        } catch (RuntimeException e) {
            parentObs.error(e);
            throw e;
        } finally {
            parentObs.stop();
        }
    }

    private BrowserAnnotationResponse assembleResponse(
            BrowserAnnotateRequest.PageSnapshot snapshot,
            String requestId,
            InferenceResult inference,
            RequestContext context,
            Set<String> pageHitEntityIds,
            RelatedResult related,
            RecommendationResult recommendations,
            Observation obs) {
        // ADR-0005: run EntityLinkingService on every request (not just
        // debug). pageEntities are derived from its anchors. The old
        // toPageEntities path remains as a feature-flag fallback while
        // linking.enabled=true is the default for production.
        EntityLinkingResult entityLinkingResult =
                linkingProperties.enabled() && entityLinkingService != null
                        ? entityLinkingService.link(
                                snapshot,
                                flattenSignals(inference.debugProvenanceByEntity()),
                                inference.nerSpans(),
                                inference.entitiesById(),
                                topicFitService,
                                context)
                        : null;

        List<BrowserAnnotationResponse.AnnotationEntity> pageEntities =
                entityLinkingResult != null
                        ? pageEntitiesFromAnchors(
                                entityLinkingResult, inference.entitiesById())
                        : toPageEntities(inference.entitiesById(), inference.scores());

        Set<String> anchorEntityIds =
                entityLinkingResult != null
                        ? entityLinkingResult.anchors().stream()
                                .map(Anchor::entityId)
                                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new))
                        : new LinkedHashSet<>(inference.entitiesById().keySet());

        List<BrowserAnnotationResponse.AnnotationAlternative> alternatives =
                toAlternatives(pageEntities, related.relatedEntitiesById(), related.alternatives());

        // ADR-0005: graph relations + bridges only surface when BOTH endpoints
        // are in the trusted anchor set. If zero anchors, emit zero
        // relations/bridges.
        List<BrowserAnnotationResponse.AnnotationRelation> graphRelations =
                anchorEntityIds.isEmpty()
                        ? List.of()
                        : toGraphRelations(
                                pageEntities,
                                related.relatedEntitiesById(),
                                related.graphRelations(),
                                anchorEntityIds);
        List<BrowserAnnotationResponse.AnnotationBridgeSuggestion> bridgeSuggestions =
                anchorEntityIds.isEmpty()
                        ? List.of()
                        : toBridgeSuggestions(
                                anchorEntityIds,
                                recommendations.recommendationResponse(),
                                recommendations.entitiesById());
        List<BrowserAnnotationResponse.Recommendation> recommendationCards =
                anchorEntityIds.isEmpty() ? List.of() : toRecommendations(recommendations);
        List<BrowserAnnotationResponse.AnnotationSearchLink> searchLinks =
                buildSearchLinks(pageEntities);

        String headStatus =
                determineHeadStatus(
                        snapshot, pageEntities, related.degraded(), recommendations.degraded());
        String generatedAt =
                OffsetDateTime.now(ZoneOffset.UTC).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        Map<String, List<SignalSource>> debugProvenance =
                properties.debug() ? toDebugProvenance(inference.debugProvenanceByEntity()) : null;
        Map<String, List<String>> candidateSources =
                properties.debug() ? toCandidateSources(debugProvenance) : null;

        obs.lowCardinalityKeyValue("tp.head_status", headStatus);
        obs.lowCardinalityKeyValue("tp.entity_count", String.valueOf(pageEntities.size()));
        BrowserAnnotationResponse.RankingTelemetry rankingTelemetry =
                buildRankingTelemetry(pageEntities);

        return new BrowserAnnotationResponse(
                headStatus,
                pageEntities,
                alternatives,
                graphRelations,
                bridgeSuggestions,
                List.of(),
                searchLinks,
                recommendationCards,
                rankingTelemetry,
                new BrowserAnnotationResponse.Metadata(
                        requestId,
                        generatedAt,
                        "browser_sidepanel",
                        "browser_ranker",
                        recommendations.degraded()
                                ? null
                                : blankToNull(
                                        recommendations
                                                .recommendationResponse()
                                                .getActiveModelVersion()),
                        recommendations.degraded()),
                properties.debug()
                        ? new BrowserAnnotationResponse.AnnotationDebug(
                                debugProvenance,
                                candidateSources,
                                List.of(),
                                entityLinkingResult)
                        : null);
    }

    private BrowserAnnotationResponse.RankingTelemetry buildRankingTelemetry(
            List<BrowserAnnotationResponse.AnnotationEntity> pageEntities) {
        if (!properties.rankingShadowEnabled()) {
            return null;
        }

        DeterministicV1CandidateProvider candidateProvider =
                new DeterministicV1CandidateProvider(toCandidateSet(pageEntities));
        CandidateSet candidates = candidateProvider.candidates();
        FeatureMap features = new DeterministicV1FeatureExtractor().features(candidates);
        RankedCandidates active =
                observeStage(
                        "techpulse.browser.ranking.active",
                        obs -> {
                            obs.lowCardinalityKeyValue("tp.ranker", DeterministicV1Ranker.ID);
                            obs.lowCardinalityKeyValue(
                                    "tp.candidate_count",
                                    String.valueOf(candidates.candidates().size()));
                            return new DeterministicV1Ranker().rank(candidates, features);
                        });
        SurfaceableCards surfaceableCards = new DeterministicV1PolicyGate().surface(active);
        RankedCandidates shadow =
                observeStage(
                        "techpulse.browser.ranking.shadow",
                        obs -> {
                            obs.lowCardinalityKeyValue("tp.ranker", MlLtrV0ShadowRanker.ID);
                            obs.lowCardinalityKeyValue(
                                    "tp.candidate_count",
                                    String.valueOf(surfaceableCards.cards().size()));
                            return new MlLtrV0ShadowRanker().rank(candidates, features);
                        });

        return new BrowserAnnotationResponse.RankingTelemetry(
                active.ranker(),
                shadow.ranker(),
                toRankingScores(active),
                toRankingScores(shadow),
                rankDiff(active, shadow));
    }

    private CandidateSet toCandidateSet(
            List<BrowserAnnotationResponse.AnnotationEntity> pageEntities) {
        return new CandidateSet(
                pageEntities.stream()
                        .map(
                                entity ->
                                        new CandidateSet.Candidate(
                                                entity.id(), entity.label(), entity.score()))
                        .toList());
    }

    private List<BrowserAnnotationResponse.RankingScore> toRankingScores(
            RankedCandidates rankedCandidates) {
        return rankedCandidates.candidates().stream()
                .map(
                        candidate ->
                                new BrowserAnnotationResponse.RankingScore(
                                        candidate.id(), candidate.score(), candidate.rank()))
                .toList();
    }

    private List<BrowserAnnotationResponse.RankingDiff> rankDiff(
            RankedCandidates active, RankedCandidates shadow) {
        Map<String, Integer> shadowRanks = new HashMap<>();
        for (RankedCandidates.RankedCandidate candidate : shadow.candidates()) {
            shadowRanks.put(candidate.id(), candidate.rank());
        }
        List<BrowserAnnotationResponse.RankingDiff> diff = new ArrayList<>();
        for (RankedCandidates.RankedCandidate candidate : active.candidates()) {
            int shadowRank = shadowRanks.getOrDefault(candidate.id(), 0);
            diff.add(
                    new BrowserAnnotationResponse.RankingDiff(
                            candidate.id(),
                            candidate.rank(),
                            shadowRank,
                            shadowRank - candidate.rank()));
        }
        return diff;
    }

    private <T> T observeStage(String name, Function<Observation, T> body) {
        Observation obs = Observation.createNotStarted(name, observationRegistry);
        obs.start();
        try (Observation.Scope ignored = obs.openScope()) {
            return body.apply(obs);
        } catch (RuntimeException e) {
            obs.error(e);
            throw e;
        } finally {
            obs.stop();
        }
    }

    public BrowserEventsBatchResponse ingestEvents(BrowserEventsBatchRequest request) {
        Observation obs =
                Observation.createNotStarted("techpulse.browser.events.ingest", observationRegistry)
                        .lowCardinalityKeyValue("tp.surface", "browser_sidepanel");
        obs.start();
        try (Observation.Scope ignored = obs.openScope()) {
            List<BrowserEventsBatchRequest.BrowserEventEnvelope> events =
                    request == null || request.events() == null ? List.of() : request.events();
            obs.lowCardinalityKeyValue("tp.batch_size", String.valueOf(events.size()));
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
                                RecordUserEventRequest.newBuilder()
                                        .setEvent(envelope.build())
                                        .build());
                if (!response.getStatus().isBlank()) {
                    accepted++;
                } else {
                    rejected.add(
                            new BrowserEventsBatchResponse.RejectedEvent(
                                    event.eventId(), "downstream_rejected"));
                }
            }

            obs.lowCardinalityKeyValue("tp.accepted_count", String.valueOf(accepted));
            obs.lowCardinalityKeyValue("tp.rejected_count", String.valueOf(rejected.size()));
            return new BrowserEventsBatchResponse(accepted, List.copyOf(rejected));
        } catch (RuntimeException e) {
            obs.error(e);
            throw e;
        } finally {
            obs.stop();
        }
    }

    private InferenceResult inferEntities(
            BrowserAnnotateRequest.PageSnapshot snapshot, RequestContext context) {
        EntityExtractionStrategy strategy = resolveStrategy();
        CompletableFuture<ExtractionRun> extractedFuture =
                CompletableFuture.supplyAsync(() -> runPrimaryExtraction(strategy, snapshot, context));
        CompletableFuture<NerSidecarOutcome> nerSidecarFuture =
                CompletableFuture.supplyAsync(() -> fetchNerSidecarCandidates(snapshot));
        CompletableFuture.allOf(extractedFuture, nerSidecarFuture).join();

        ExtractionRun extractionRun = extractedFuture.join();
        NerSidecarOutcome nerSidecar = nerSidecarFuture.join();
        boolean degraded = extractionRun.degraded() || nerSidecar.degraded();

        Map<String, CandidateAggregate> extractedAggregates =
                aggregateCandidates(extractionRun.candidates());
        Map<String, CandidateAggregate> extractedWithSidecar =
                mergeCandidateAggregates(extractedAggregates, nerSidecar.aggregates());
        DenseRetrievalOutcome denseRetrieval =
                fetchDenseRetrievalCandidates(snapshot, context, extractedWithSidecar.keySet());
        degraded = degraded || denseRetrieval.degraded();

        Map<String, CandidateAggregate> allAggregates =
                mergeCandidateAggregates(extractedWithSidecar, denseRetrieval.aggregates());
        Map<String, CandidateAggregate> rankingAggregates = new LinkedHashMap<>(extractedAggregates);
        if (nerSidecarProperties.active()) {
            rankingAggregates = mergeCandidateAggregates(rankingAggregates, nerSidecar.aggregates());
        }
        if (denseRetrievalProperties.active()) {
            rankingAggregates = mergeCandidateAggregates(rankingAggregates, denseRetrieval.aggregates());
        }
        LinkedHashMap<String, List<SignalSource>> debugProvenanceByEntity =
                toProvenanceMap(allAggregates);

        if (rankingAggregates.isEmpty()) {
            return new InferenceResult(
                    new LinkedHashMap<>(),
                    new LinkedHashMap<>(),
                    new LinkedHashMap<>(),
                    debugProvenanceByEntity,
                    nerSidecar.spans(),
                    degraded);
        }

        Map<String, Entity> hydratedEntities = new HashMap<>();
        try {
            BatchEntityResponse response =
                    grpcClients
                            .getCatalogServiceStub()
                            .batchGetEntities(
                                    BatchGetEntitiesRequest.newBuilder()
                                            .addAllIds(rankingAggregates.keySet())
                                            .setContext(context)
                                            .build());
            for (Entity entity : response.getEntitiesList()) {
                hydratedEntities.put(entity.getId(), entity);
            }
        } catch (Exception e) {
            degraded = true;
            log.warn("browser annotate entity hydration failed: {}", e.getMessage());
        }

        Map<String, Double> topicFitScores =
                topicFitService.fitScores(
                        snapshot.visibleText(), hydratedEntities.keySet(), context);

        final Map<String, CandidateAggregate> finalRankingAggregates = rankingAggregates;
        List<RankedEntity> ranked =
                hydratedEntities.entrySet().stream()
                        .map(
                                entry -> {
                                    CandidateAggregate aggregate =
                                            finalRankingAggregates.getOrDefault(
                                                    entry.getKey(), CandidateAggregate.empty());
                                    double penalizedScore =
                                            applyCorroborationPenalty(
                                                    normalizeScore(aggregate.score()),
                                                    aggregate.provenance(),
                                                    entry.getValue(),
                                                    corroborationProperties);
                                    Double topicFit = topicFitScores.get(entry.getKey());
                                    if (penalizedScore < topicFitProperties.minConfidentScore()
                                            && topicFit != null) {
                                        if (topicFit < topicFitProperties.topicFitThreshold()) {
                                            return null;
                                        }
                                        double rescued =
                                                topicFit * topicFitProperties.rescueCeiling();
                                        penalizedScore = Math.max(penalizedScore, rescued);
                                    }
                                    return new RankedEntity(
                                            entry.getKey(),
                                            entry.getValue(),
                                            penalizedScore,
                                            List.copyOf(aggregate.provenance()));
                                })
                        .filter(Objects::nonNull)
                        .sorted(
                                Comparator.<RankedEntity>comparingDouble(RankedEntity::score)
                                        .reversed()
                                        .thenComparing(
                                                entry -> entry.entity().getQualityScore(),
                                                Comparator.reverseOrder())
                                        .thenComparing(RankedEntity::entityId))
                        .limit(properties.pageEntityLimit())
                        .toList();

        LinkedHashMap<String, Entity> entitiesById = new LinkedHashMap<>();
        LinkedHashMap<String, Double> scoresById = new LinkedHashMap<>();
        LinkedHashMap<String, List<SignalSource>> provenanceByEntity = new LinkedHashMap<>();
        for (RankedEntity entry : ranked) {
            entitiesById.put(entry.entityId(), entry.entity());
            scoresById.put(entry.entityId(), entry.score());
            provenanceByEntity.put(entry.entityId(), entry.provenance());
        }
        return new InferenceResult(
                entitiesById,
                scoresById,
                provenanceByEntity,
                debugProvenanceByEntity,
                nerSidecar.spans(),
                degraded);
    }

    private RelatedResult fetchRelatedData(
            Map<String, Entity> pageEntities,
            RequestContext context,
            Set<String> pageHitEntityIds) {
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
                            new AdjacencyWithSource(
                                    entityId,
                                    adjacency.getToEntityId(),
                                    relationType,
                                    adjacency.getWeight());
                    if ("alternative_to".equals(relationType)) {
                        alternatives.add(withSource);
                    } else {
                        graphRelations.add(withSource);
                    }
                }
                alternativesBySource.put(entityId, alternatives);
            } catch (Exception e) {
                degraded = true;
                log.warn(
                        "browser annotate graph fallback failed for '{}': {}",
                        entityId,
                        e.getMessage());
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

        return new RelatedResult(
                alternativesBySource, graphRelations, relatedEntitiesById, degraded);
    }

    private RecommendationResult fetchRecommendations(
            BrowserAnnotateRequest.PageSnapshot snapshot,
            Set<String> pageEntityIds,
            RequestContext context) {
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

    /**
     * ADR-0005: build pageEntities from the EntityLinkingService's anchors.
     * Each anchor → one AnnotationEntity with score = anchor.confidence.
     * Unanchored LINKED entities are not surfaced (operators see them in
     * debug.entityLinkingResult.mentions). Unknown tech spans go to
     * debug.unresolvedTechEntities.
     */
    private List<BrowserAnnotationResponse.AnnotationEntity> pageEntitiesFromAnchors(
            EntityLinkingResult linkingResult, Map<String, Entity> hydratedEntities) {
        List<BrowserAnnotationResponse.AnnotationEntity> results = new ArrayList<>();
        for (Anchor anchor : linkingResult.anchors()) {
            Entity entity = hydratedEntities.get(anchor.entityId());
            if (entity == null) {
                continue;
            }
            results.add(
                    new BrowserAnnotationResponse.AnnotationEntity(
                            entity.getId(),
                            displayName(entity),
                            anchor.confidence(),
                            entity.getDescription(),
                            "backend"));
        }
        return results;
    }

    private List<BrowserAnnotationResponse.AnnotationEntity> toPageEntities(
            Map<String, Entity> entitiesById, Map<String, Double> scores) {
        List<BrowserAnnotationResponse.AnnotationEntity> results =
                new ArrayList<>(entitiesById.size());
        for (Map.Entry<String, Entity> entry : entitiesById.entrySet()) {
            Entity entity = entry.getValue();
            results.add(
                    new BrowserAnnotationResponse.AnnotationEntity(
                            entity.getId(),
                            displayName(entity),
                            scores.getOrDefault(entry.getKey(), 0.0d),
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
            List<AdjacencyWithSource> relations,
            Set<String> pageHitEntityIds) {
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
            boolean coOccurs = pageHitEntityIds.contains(relation.targetId());
            double boost = coOccurs ? properties.coOccurrenceBoost() : 1.0d;
            double rerankedScore = relation.weight() * boost;
            String reasonCode = coOccurs ? "co_occurrence" : "graph_only";
            results.add(
                    new BrowserAnnotationResponse.AnnotationRelation(
                            relation.sourceId()
                                    + "|"
                                    + relation.targetId()
                                    + "|"
                                    + relation.relationType(),
                            pageEntityLabels.getOrDefault(relation.sourceId(), relation.sourceId()),
                            displayName(related),
                            relation.relationType(),
                            reasonCode,
                            rerankedScore));
        }
        results.sort(
                Comparator.comparingDouble(
                                BrowserAnnotationResponse.AnnotationRelation::rerankedScore)
                        .reversed());
        return results;
    }

    private List<BrowserAnnotationResponse.AnnotationBridgeSuggestion> toBridgeSuggestions(
            Set<String> pageEntityIds,
            DiscoverTechnologiesResponse response,
            Map<String, Entity> entitiesById) {
        if (response == null) {
            return List.of();
        }

        Map<String, List<AliasEnrichment>> enrichmentByEntityId =
                aliasDictionaryService == null
                        ? Map.of()
                        : aliasDictionaryService.aliasEnrichmentByEntityId();

        List<BrowserAnnotationResponse.AnnotationBridgeSuggestion> results = new ArrayList<>();
        int droppedByGovernance = 0;
        for (Recommendation recommendation : response.getRecommendationsList()) {
            if (pageEntityIds.contains(recommendation.getEntityId())) {
                continue;
            }
            Entity entity = entitiesById.get(recommendation.getEntityId());
            if (entity == null) {
                continue;
            }
            if (!isBridgeSurfaceable(
                    entity, enrichmentByEntityId.getOrDefault(entity.getId(), List.of()))) {
                droppedByGovernance++;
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
        if (droppedByGovernance > 0) {
            log.debug(
                    "browser bridge governance filter dropped {} recommendations", droppedByGovernance);
        }
        return results;
    }

    // Registry-proof alias kinds. A match against npm/pypi/github (package,
    // repo, url_fragment) is concrete evidence the entity exists in a real
    // tech registry, so it stands alone as a bridge signal.
    private static final Set<String> BRIDGE_REGISTRY_PROOF_ALIAS_KINDS =
            Set.of("package", "repo", "url_fragment");
    private static final Set<String> BRIDGE_POSITIVE_ENTITY_TYPES =
            Set.of(
                    "programming_language",
                    "framework",
                    "library",
                    "database",
                    "company",
                    "service",
                    "tool");
    // Tech-relevance threshold for the bridge positive-signal gate. 0.8
    // leaves room for the curated_bootstrap floor (0.85, V23 backfill) and
    // future catalog-observable boosts (registered package with real-world
    // downloads, hot GitHub repos, etc.) while dropping the generic
    // wikidata/github defaults (0.65) that otherwise rescued common-word
    // aliases like "With" and "Make" via weak backfill alone.
    private static final float BRIDGE_TECH_RELEVANCE_MIN = 0.8f;
    // Quality floor for "soft" positive signals (positive entity_type with
    // default tech_relevance). Prevents obscure wikidata entries like
    // "Biochemical Algorithms Library" (entity_type=library, BALL acronym,
    // tech_relevance=0.65 default, quality_score=0.4) from leaking onto
    // bridges just because the entity type happens to be in the positive
    // set. Curated/well-sourced entities sit at 0.7–0.95 quality, so 0.6
    // keeps legit-but-niche tools (e.g. GLiNER at 0.7) without rescuing
    // the wikidata long tail.
    private static final float BRIDGE_MIN_QUALITY_FOR_SOFT_SIGNAL = 0.6f;

    boolean isBridgeSurfaceable(Entity entity, List<AliasEnrichment> enrichment) {
        if (!bridgeSurfaceProperties.enabled()) {
            return true;
        }
        // Stage 1 (negative gate): drop entities whose enrichment is
        // dominated by excluded kinds (common_word / generated) or
        // never-surface policy with high ambiguity. This still uses the
        // "any principled alias rescues" logic — necessary for entities
        // whose only alias is the canonical name.
        if (enrichment != null && !enrichment.isEmpty()) {
            boolean hasPrincipledSurfaceableAlias =
                    enrichment.stream()
                            .anyMatch(
                                    e ->
                                            e.getSurfaceable()
                                                    && !bridgeSurfaceProperties
                                                            .excludedMatchPolicies()
                                                            .contains(e.getMatchPolicy())
                                                    && !bridgeSurfaceProperties
                                                            .excludedAliasKinds()
                                                            .contains(e.getAliasKind())
                                                    && e.getAmbiguityScore()
                                                            < bridgeSurfaceProperties
                                                                    .maxAmbiguityScore());
            if (!hasPrincipledSurfaceableAlias) {
                return false;
            }
        }

        // Stage 2 (positive signal gate — ADR-0005 follow-up): even with
        // a non-excluded alias, require the entity to exhibit AT LEAST ONE
        // positive tech signal. Prevents "Make" (canonical, type=unknown,
        // default tech_relevance_score) from leaking, AND prevents niche
        // wikidata rows like "Biochemical Algorithms Library" (BALL
        // acronym, type=library, default tech_relevance_score, low
        // quality_score) from piggy-backing on entity_type alone.
        //
        // Signals that pass alone:
        //   - tech_relevance_score ≥ BRIDGE_TECH_RELEVANCE_MIN (curated or
        //     catalog-boosted — the primary signal)
        //   - at least one alias with alias_kind ∈ registry-proof set
        //     (package, repo, url_fragment — concrete registry evidence)
        //
        // Soft signals that require quality_score ≥ floor:
        //   - entity_type ∈ BRIDGE_POSITIVE_ENTITY_TYPES when both the
        //     tech-relevance and registry-proof gates miss. The quality
        //     floor rescues GLiNER-tier catalog entries while dropping
        //     wikidata-default long-tail acronyms like BALL.
        //
        // If enrichment is ENTIRELY ABSENT, the gate is skipped — that
        // path defers to stage-1's "no exclusion" default so newly-loaded
        // rows aren't dropped before enrichment runs.
        if (enrichment != null && !enrichment.isEmpty()) {
            boolean techRelevant =
                    entity.getTechRelevanceScore() >= BRIDGE_TECH_RELEVANCE_MIN;
            boolean hasRegistryProof =
                    enrichment.stream()
                            .anyMatch(
                                    e ->
                                            BRIDGE_REGISTRY_PROOF_ALIAS_KINDS.contains(
                                                    e.getAliasKind()));
            boolean positiveTypeWithQuality =
                    BRIDGE_POSITIVE_ENTITY_TYPES.contains(entity.getEntityType())
                            && entity.getQualityScore()
                                    >= BRIDGE_MIN_QUALITY_FOR_SOFT_SIGNAL;
            if (!(techRelevant || hasRegistryProof || positiveTypeWithQuality)) {
                return false;
            }
        }

        // Stage 3 (quality_score floor, opt-in): admin knob for extra
        // conservatism when enrichment hasn't run everywhere.
        if (bridgeSurfaceProperties.qualityScoreFloor() > 0.0f
                && entity.getQualityScore() < bridgeSurfaceProperties.qualityScoreFloor()) {
            return false;
        }
        return true;
    }

    List<BrowserAnnotationResponse.Recommendation> toRecommendations(
            RecommendationResult recommendationResult) {
        if (recommendationResult.degraded()
                || recommendationResult.recommendationResponse() == null) {
            return List.of();
        }

        Map<String, List<AliasEnrichment>> enrichmentByEntityId =
                aliasDictionaryService == null
                        ? Map.of()
                        : aliasDictionaryService.aliasEnrichmentByEntityId();

        List<BrowserAnnotationResponse.Recommendation> results = new ArrayList<>();
        int droppedByGovernance = 0;
        for (Recommendation recommendation :
                recommendationResult.recommendationResponse().getRecommendationsList().stream()
                        .limit(10)
                        .toList()) {
            Entity entity = recommendationResult.entitiesById().get(recommendation.getEntityId());
            if (entity != null
                    && !isBridgeSurfaceable(
                            entity,
                            enrichmentByEntityId.getOrDefault(entity.getId(), List.of()))) {
                droppedByGovernance++;
                continue;
            }
            results.add(
                    new BrowserAnnotationResponse.Recommendation(
                            recommendation.getEntityId(),
                            entity != null
                                    ? entity.getCanonicalName()
                                    : recommendation.getEntityId(),
                            recommendation.getScore(),
                            recommendation.getReasonRefsList().stream()
                                    .map(reason -> reason.getKey())
                                    .toList()));
        }
        if (droppedByGovernance > 0) {
            log.debug(
                    "browser recommendation governance filter dropped {} entries",
                    droppedByGovernance);
        }
        return results;
    }

    private List<BrowserAnnotationResponse.AnnotationSearchLink> buildSearchLinks(
            List<BrowserAnnotationResponse.AnnotationEntity> pageEntities) {
        if (properties.frontendBaseUrl().isBlank()) {
            return List.of();
        }
        List<BrowserAnnotationResponse.AnnotationSearchLink> results = new ArrayList<>();
        for (BrowserAnnotationResponse.AnnotationEntity entity :
                pageEntities.stream().limit(properties.searchLinkLimit()).toList()) {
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

    private String determineHeadStatus(
            BrowserAnnotateRequest.PageSnapshot snapshot,
            List<BrowserAnnotationResponse.AnnotationEntity> pageEntities,
            boolean relatedDegraded,
            boolean recommendationDegraded) {
        boolean hasRenderableData = !pageEntities.isEmpty();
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

    private ExtractionRun runPrimaryExtraction(
            EntityExtractionStrategy strategy,
            BrowserAnnotateRequest.PageSnapshot snapshot,
            RequestContext context) {
        try {
            return new ExtractionRun(strategy.extract(snapshot, context), false);
        } catch (Exception e) {
            log.warn(
                    "browser annotate strategy '{}' failed: {}",
                    properties.extractionStrategy(),
                    e.getMessage());
            return new ExtractionRun(List.of(), true);
        }
    }

    private NerSidecarOutcome fetchNerSidecarCandidates(BrowserAnnotateRequest.PageSnapshot snapshot) {
        if (aliasDictionaryService == null || nerSidecarProperties.baseUrl().isBlank()) {
            return NerSidecarOutcome.empty();
        }

        String pageText = buildNerSidecarText(snapshot);
        if (pageText.isBlank()) {
            return NerSidecarOutcome.empty();
        }

        try {
            NerSidecarClient.SpanResponse response =
                    nerSidecarClient.findSpans(pageText, nerSidecarProperties.labels());
            if (response.degraded()) {
                log.warn("browser annotate degraded=ner_sidecar reason=sidecar_degraded");
                return new NerSidecarOutcome(new LinkedHashMap<>(), response.spans(), true);
            }

            Map<String, String> aliases = aliasDictionaryService.patternToEntityId();
            List<ExtractionCandidate> candidates = new ArrayList<>();
            List<NerSidecarClient.SpanHit> acceptedSpans = new ArrayList<>();
            for (NerSidecarClient.SpanHit span : response.spans()) {
                if (span == null
                        || span.text() == null
                        || span.text().isBlank()
                        || span.score() < nerSidecarProperties.minSpanScore()) {
                    continue;
                }
                acceptedSpans.add(span);
                String entityId = aliases.get(normalizeAlias(span.text()));
                if (entityId == null || entityId.isBlank()) {
                    continue;
                }
                candidates.add(
                        new ExtractionCandidate(
                                entityId,
                                span.score(),
                                List.of(
                                        SignalSource.withMentions(
                                                "gliner_span",
                                                span.score(),
                                                1,
                                                1))));
            }
            return new NerSidecarOutcome(
                    new LinkedHashMap<>(aggregateCandidates(candidates)), List.copyOf(acceptedSpans), false);
        } catch (Exception e) {
            log.warn("browser annotate degraded=ner_sidecar reason={}", e.getMessage());
            return new NerSidecarOutcome(new LinkedHashMap<>(), List.of(), true);
        }
    }

    private DenseRetrievalOutcome fetchDenseRetrievalCandidates(
            BrowserAnnotateRequest.PageSnapshot snapshot,
            RequestContext context,
            Set<String> existingCandidateIds) {
        String pageText = buildDenseRetrievalText(snapshot);
        if (pageText.isBlank()) {
            return DenseRetrievalOutcome.empty();
        }

        try {
            FindEntitiesByTextResponse response =
                    grpcClients
                            .getCatalogServiceStub()
                            .withDeadlineAfter(
                                    denseRetrievalProperties.timeoutMs(), TimeUnit.MILLISECONDS)
                            .findEntitiesByText(
                                    FindEntitiesByTextRequest.newBuilder()
                                            .setContext(context)
                                            .setText(pageText)
                                            .setTopK(denseRetrievalProperties.topK())
                                            .setMinSimilarity(
                                                    (float)
                                                            denseRetrievalProperties
                                                                    .minSimilarity())
                                            .build());
            if (response.getDegraded()) {
                log.warn(
                        "browser annotate degraded=dense_text reason=embed_text_unavailable model_version={}",
                        response.getModelVersion());
                return new DenseRetrievalOutcome(new LinkedHashMap<>(), true);
            }

            Set<String> seen = new HashSet<>(existingCandidateIds);
            List<ExtractionCandidate> candidates = new ArrayList<>();
            for (EntitySimilarity match : response.getMatchesList()) {
                if (match.getEntityId().isBlank() || seen.contains(match.getEntityId())) {
                    continue;
                }
                seen.add(match.getEntityId());
                candidates.add(
                        new ExtractionCandidate(
                                match.getEntityId(),
                                match.getSimilarity(),
                                List.of(
                                        SignalSource.withMentions(
                                                "dense_text", match.getSimilarity(), 1, 1))));
            }
            return new DenseRetrievalOutcome(
                    new LinkedHashMap<>(aggregateCandidates(candidates)), false);
        } catch (StatusRuntimeException e) {
            log.warn("browser annotate degraded=dense_text reason={}", e.getStatus());
            return new DenseRetrievalOutcome(new LinkedHashMap<>(), true);
        } catch (Exception e) {
            log.warn("browser annotate degraded=dense_text reason={}", e.getMessage());
            return new DenseRetrievalOutcome(new LinkedHashMap<>(), true);
        }
    }

    private String buildDenseRetrievalText(BrowserAnnotateRequest.PageSnapshot snapshot) {
        List<String> parts = new ArrayList<>();
        if (!safe(snapshot.title()).isBlank()) {
            parts.add(snapshot.title());
        }
        if (!safe(snapshot.selectedText()).isBlank()) {
            parts.add(snapshot.selectedText());
        }
        if (snapshot.headings() != null) {
            for (BrowserAnnotateRequest.PageHeading heading : snapshot.headings()) {
                if (heading != null && heading.text() != null && !heading.text().isBlank()) {
                    parts.add(heading.text());
                }
            }
        }
        return truncate(
                normalizeWhitespace(String.join("\n", parts)),
                denseRetrievalProperties.pageTextCharBudget());
    }

    private String buildNerSidecarText(BrowserAnnotateRequest.PageSnapshot snapshot) {
        String visibleText = normalizeWhitespace(snapshot.visibleText());
        if (!visibleText.isBlank()) {
            return truncate(visibleText, nerSidecarProperties.pageTextCharBudget());
        }
        return truncate(buildDenseRetrievalText(snapshot), nerSidecarProperties.pageTextCharBudget());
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

    private String normalizeWhitespace(String value) {
        return safe(value).replaceAll("\\s+", " ").trim();
    }

    private String normalizeAlias(String value) {
        return normalizeWhitespace(value).toLowerCase(Locale.ROOT);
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

    double applyCorroborationPenalty(
            double normalizedScore,
            List<SignalSource> provenance,
            Entity hydrated,
            CorroborationProperties config) {
        if (!config.enabled()
                || normalizedScore <= 0.0d
                || provenance == null
                || provenance.isEmpty()) {
            return normalizedScore;
        }

        Entity entity = hydrated == null ? Entity.getDefaultInstance() : hydrated;
        long distinctAnchorZones =
                provenance.stream()
                        .map(SignalSource::kind)
                        .filter(config.anchorZones()::contains)
                        .distinct()
                        .count();
        int bodyMentions =
                provenance.stream()
                        .filter(signal -> config.bodyOnlyKinds().contains(signal.kind()))
                        .mapToInt(SignalSource::mentionCount)
                        .sum();
        int bodyDistinctSentences =
                provenance.stream()
                        .filter(signal -> config.bodyOnlyKinds().contains(signal.kind()))
                        .mapToInt(SignalSource::distinctSentenceCount)
                        .sum();
        boolean bodyOnly =
                provenance.stream()
                        .map(SignalSource::kind)
                        .allMatch(config.bodyOnlyKinds()::contains);

        double penalty = 1.0d;
        if (bodyOnly
                && distinctAnchorZones < config.minZoneDiversityForBodyOnly()
                && bodyDistinctSentences < 2
                && bodyMentions < 2) {
            penalty *= config.singleMentionBodyPenalty();
        }

        double quality =
                Math.max(config.qualityScoreFloor(), Math.min(1.0d, entity.getQualityScore()));
        penalty *= quality;

        double zoneTerm = 1.0d - Math.exp(-config.zoneDiversityWeight() * distinctAnchorZones);
        double bodyCorroborationFloor =
                (bodyDistinctSentences >= 2 || bodyMentions >= 3) ? 0.5d : 0.0d;
        double mentionBoost = Math.min(0.25d, 0.08d * Math.log1p(bodyMentions));
        double corroboration = Math.max(zoneTerm, bodyCorroborationFloor);
        if (!bodyOnly && distinctAnchorZones >= config.minZoneDiversityForBodyOnly()) {
            corroboration = Math.max(corroboration, 0.65d);
        }
        if (bodyMentions > 0) {
            corroboration = Math.min(1.0d, corroboration + mentionBoost);
        }

        return normalizedScore * penalty * corroboration;
    }

    private EntityExtractionStrategy resolveStrategy() {
        String configuredName = properties.extractionStrategy();
        EntityExtractionStrategy configuredStrategy = strategies.get(configuredName);
        if (configuredStrategy != null) {
            return configuredStrategy;
        }
        log.warn(
                "unknown browser extraction strategy '{}'; falling back to '{}'",
                configuredName,
                DEFAULT_STRATEGY);
        EntityExtractionStrategy fallback = strategies.get(DEFAULT_STRATEGY);
        if (fallback != null) {
            return fallback;
        }
        throw new IllegalStateException("missing extraction strategy bean: " + DEFAULT_STRATEGY);
    }

    private Map<String, CandidateAggregate> aggregateCandidates(
            List<ExtractionCandidate> candidates) {
        Map<String, CandidateAggregate> aggregates = new LinkedHashMap<>();
        for (ExtractionCandidate candidate : candidates) {
            if (candidate == null
                    || candidate.entityId() == null
                    || candidate.entityId().isBlank()) {
                continue;
            }
            aggregates.compute(
                    candidate.entityId(),
                    (entityId, existing) -> {
                        if (existing == null) {
                            return new CandidateAggregate(
                                    candidate.score(),
                                    new ArrayList<>(
                                            candidate.provenance() == null
                                                    ? List.of()
                                                    : candidate.provenance()));
                        }
                        List<SignalSource> combined = new ArrayList<>(existing.provenance());
                        if (candidate.provenance() != null) {
                            combined.addAll(candidate.provenance());
                        }
                        return new CandidateAggregate(
                                existing.score() + candidate.score(), combined);
                    });
        }
        return aggregates;
    }

    private Map<String, CandidateAggregate> mergeCandidateAggregates(
            Map<String, CandidateAggregate> primary, Map<String, CandidateAggregate> secondary) {
        LinkedHashMap<String, CandidateAggregate> merged = new LinkedHashMap<>(primary);
        secondary.forEach(
                (entityId, aggregate) ->
                        merged.merge(
                                entityId,
                                aggregate,
                                (left, right) -> {
                                    List<SignalSource> combined =
                                            new ArrayList<>(left.provenance());
                                    combined.addAll(right.provenance());
                                    return new CandidateAggregate(
                                            left.score() + right.score(), combined);
                                }));
        return merged;
    }

    private LinkedHashMap<String, List<SignalSource>> toProvenanceMap(
            Map<String, CandidateAggregate> aggregates) {
        LinkedHashMap<String, List<SignalSource>> provenance = new LinkedHashMap<>();
        aggregates.forEach(
                (entityId, aggregate) ->
                        provenance.put(entityId, List.copyOf(aggregate.provenance())));
        return provenance;
    }

    private Map<String, List<SignalSource>> toDebugProvenance(
            Map<String, List<SignalSource>> provenanceByEntity) {
        return provenanceByEntity;
    }

    private List<SignalSource> flattenSignals(
            Map<String, List<SignalSource>> provenanceByEntity) {
        if (provenanceByEntity == null || provenanceByEntity.isEmpty()) {
            return List.of();
        }
        List<SignalSource> signals = new ArrayList<>();
        for (List<SignalSource> provenance : provenanceByEntity.values()) {
            if (provenance != null) {
                signals.addAll(provenance);
            }
        }
        return List.copyOf(signals);
    }

    private Map<String, List<String>> toCandidateSources(
            Map<String, List<SignalSource>> provenanceByEntity) {
        Map<String, List<String>> candidateSources = new LinkedHashMap<>();
        for (Map.Entry<String, List<SignalSource>> entry : provenanceByEntity.entrySet()) {
            List<String> kinds =
                    entry.getValue().stream()
                            .map(SignalSource::kind)
                            .filter(kind -> kind != null && !kind.isBlank())
                            .distinct()
                            .toList();
            candidateSources.put(entry.getKey(), kinds);
        }
        return candidateSources;
    }

    private static NerSidecarProperties defaultNerSidecarProperties() {
        return new NerSidecarProperties(
                false,
                "",
                500,
                4000,
                0.3d,
                List.of(
                        "software tool",
                        "cloud platform",
                        "container technology",
                        "programming language",
                        "database",
                        "infrastructure tool"));
    }

    private static BridgeSurfaceProperties defaultBridgeSurfaceProperties() {
        return new BridgeSurfaceProperties(
                true,
                0.0f,
                0.8f,
                Set.of("common_word", "generated"),
                Set.of("never_surface", "debug_only", "title_heading_only"));
    }

    private static LinkingProperties defaultLinkingProperties() {
        return new LinkingProperties(true, 0.55d, 0.45d, 0.50d, 0.65d, 5);
    }

    private record AdjacencyWithSource(
            String sourceId, String targetId, String relationType, double weight) {}

    private record InferenceResult(
            LinkedHashMap<String, Entity> entitiesById,
            LinkedHashMap<String, Double> scores,
            LinkedHashMap<String, List<SignalSource>> provenanceByEntity,
            LinkedHashMap<String, List<SignalSource>> debugProvenanceByEntity,
            List<NerSidecarClient.SpanHit> nerSpans,
            boolean degraded) {}

    private record CandidateAggregate(double score, List<SignalSource> provenance) {
        private static CandidateAggregate empty() {
            return new CandidateAggregate(0.0d, List.of());
        }
    }

    private record ExtractionRun(List<ExtractionCandidate> candidates, boolean degraded) {}

    private record DenseRetrievalOutcome(
            LinkedHashMap<String, CandidateAggregate> aggregates, boolean degraded) {
        private static DenseRetrievalOutcome empty() {
            return new DenseRetrievalOutcome(new LinkedHashMap<>(), false);
        }
    }

    private record NerSidecarOutcome(
            LinkedHashMap<String, CandidateAggregate> aggregates,
            List<NerSidecarClient.SpanHit> spans,
            boolean degraded) {
        private static NerSidecarOutcome empty() {
            return new NerSidecarOutcome(new LinkedHashMap<>(), List.of(), false);
        }
    }

    private record RankedEntity(
            String entityId, Entity entity, double score, List<SignalSource> provenance) {}

    private record RelatedResult(
            Map<String, List<AdjacencyWithSource>> alternatives,
            List<AdjacencyWithSource> graphRelations,
            Map<String, Entity> relatedEntitiesById,
            boolean degraded) {}

    record RecommendationResult(
            DiscoverTechnologiesResponse recommendationResponse,
            Map<String, Entity> entitiesById,
            boolean degraded) {}
}

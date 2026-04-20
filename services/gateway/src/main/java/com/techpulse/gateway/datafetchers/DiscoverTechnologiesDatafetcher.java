package com.techpulse.gateway.datafetchers;

import com.netflix.graphql.dgs.DgsComponent;
import com.netflix.graphql.dgs.DgsData;
import com.netflix.graphql.dgs.InputArgument;
import com.techpulse.gateway.config.RequestContextFactory;
import com.techpulse.gateway.generated.DgsConstants;
import com.techpulse.gateway.generated.types.DiscoveryMetadata;
import com.techpulse.gateway.generated.types.DiscoveryResult;
import com.techpulse.gateway.generated.types.FeatureValue;
import com.techpulse.gateway.generated.types.RankingDebugInfo;
import com.techpulse.gateway.generated.types.RecommendedTech;
import com.techpulse.gateway.generated.types.ScoreComponent;
import com.techpulse.gateway.generated.types.Technology;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.proto.common.RequestContext;
import com.techpulse.proto.recommendation.DiscoverTechnologiesRequest;
import com.techpulse.proto.recommendation.DiscoverTechnologiesResponse;
import com.techpulse.proto.recommendation.Recommendation;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;

@DgsComponent
public class DiscoverTechnologiesDatafetcher {

    private final InternalGrpcClients grpcClients;
    private final RequestContextFactory contextFactory;

    @Autowired
    public DiscoverTechnologiesDatafetcher(
            InternalGrpcClients grpcClients, RequestContextFactory contextFactory) {
        this.grpcClients = grpcClients;
        this.contextFactory = contextFactory;
    }

    @DgsData(parentType = DgsConstants.QUERY_TYPE, field = DgsConstants.QUERY.DiscoverTechnologies)
    public DiscoveryResult discoverTechnologies(@InputArgument("input") Map<String, Object> input) {
        // 1. Parse input map (all fields optional with safe defaults)
        String query = "";
        List<String> entityIds = List.of();
        int limit = 10;
        boolean debug = false;
        String visitorId = "";
        String sessionId = "";
        boolean includeExplanation = false;

        if (input != null) {
            if (input.get("query") instanceof String q) {
                query = q;
            }
            if (input.get("entityIds") instanceof List<?> ids) {
                entityIds = ids.stream().map(Object::toString).toList();
            }
            if (input.get("limit") instanceof Number l) {
                limit = l.intValue();
            }
            if (input.get("debug") instanceof Boolean d) {
                debug = d;
            }
            if (input.get("visitorId") instanceof String v) {
                visitorId = v;
            }
            if (input.get("sessionId") instanceof String s) {
                sessionId = s;
            }
            if (input.get("includeExplanation") instanceof Boolean ie) {
                includeExplanation = ie;
            }
        }

        // 2. Build RequestContext — extend contextFactory.create() with .toBuilder()
        //    and add visitorId + sessionId + debug flag
        RequestContext context =
                contextFactory
                        .create()
                        .toBuilder()
                        .setVisitorId(visitorId)
                        .setSessionId(sessionId)
                        .setDebug(debug)
                        .build();

        // 3. Build DiscoverTechnologiesRequest
        DiscoverTechnologiesRequest request =
                DiscoverTechnologiesRequest.newBuilder()
                        .setQuery(query)
                        .addAllSeedEntityIds(entityIds)
                        .setLimit(limit)
                        .setContext(context)
                        .build();

        // 4. Call grpcClients.getRecommendationServiceStub().discoverTechnologies(request)
        DiscoverTechnologiesResponse response =
                grpcClients.getRecommendationServiceStub().discoverTechnologies(request);

        // 5. Map each Recommendation proto → RecommendedTech generated type
        boolean debugFlag = debug;
        List<RecommendedTech> items =
                response.getRecommendationsList().stream()
                        .map(rec -> toRecommendedTech(rec, debugFlag))
                        .toList();

        // 6. Build DiscoveryMetadata from response.getMetadata()
        com.techpulse.proto.common.ResponseMetadata responseMeta = response.getMetadata();
        DiscoveryMetadata metadata = new DiscoveryMetadata();
        metadata.setRequestId(responseMeta.getRequestId());
        metadata.setRankingPolicyVersion(responseMeta.getRankingPolicyRef().getVersionId());
        metadata.setFeatureSetVersion(responseMeta.getFeatureSetRef().getVersionId());
        metadata.setGeneratedAt(OffsetDateTime.now());

        // 7. Return DiscoveryResult(items, metadata)
        DiscoveryResult result = new DiscoveryResult();
        result.setItems(items);
        result.setMetadata(metadata);
        return result;
    }

    private RecommendedTech toRecommendedTech(Recommendation recommendation, boolean debug) {
        String entityId = recommendation.getEntityId();

        // For MVP, create a stub Technology with id=entityId, name=entityId, canonicalName=entityId
        // (real entity enrichment via BatchGetEntities is a follow-up)
        Technology tech = new Technology();
        tech.setId(entityId);
        tech.setName(entityId);
        tech.setCanonicalName(entityId);
        tech.setAliases(List.of());

        // reasonCodes: prefer reasonRefs list, fall back to single reason string
        List<String> reasonCodes;
        if (!recommendation.getReasonRefsList().isEmpty()) {
            reasonCodes =
                    recommendation.getReasonRefsList().stream()
                            .map(r -> r.getKey())
                            .toList();
        } else {
            reasonCodes = List.of(recommendation.getReason());
        }

        RecommendedTech item = new RecommendedTech();
        item.setTechnology(tech);
        item.setScore(recommendation.getScore());
        item.setRank(recommendation.getRank());
        item.setReasonCodes(reasonCodes);

        // debug: only when requested
        if (debug) {
            List<FeatureValue> featureValues =
                    recommendation.getFeatureValuesList().stream()
                            .map(
                                    fv -> {
                                        FeatureValue fvOut = new FeatureValue();
                                        fvOut.setName(fv.getFeatureRef().getKey());
                                        fvOut.setValue(fv.getValue());
                                        return fvOut;
                                    })
                            .toList();

            List<ScoreComponent> scoreBreakdown =
                    recommendation.getFeatureValuesList().stream()
                            .map(
                                    fv -> {
                                        ScoreComponent sc = new ScoreComponent();
                                        sc.setName(fv.getFeatureRef().getKey());
                                        sc.setWeight(fv.getWeight());
                                        sc.setContribution(fv.getContribution());
                                        return sc;
                                    })
                            .toList();

            RankingDebugInfo debugInfo = new RankingDebugInfo();
            debugInfo.setCandidateSources(List.of());
            debugInfo.setFeatureValues(featureValues);
            debugInfo.setScoreBreakdown(scoreBreakdown);
            item.setDebug(debugInfo);
        }

        return item;
    }
}

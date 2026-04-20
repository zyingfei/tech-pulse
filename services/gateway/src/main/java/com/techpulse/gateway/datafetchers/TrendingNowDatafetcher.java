package com.techpulse.gateway.datafetchers;

import com.netflix.graphql.dgs.DgsComponent;
import com.netflix.graphql.dgs.DgsData;
import com.netflix.graphql.dgs.InputArgument;
import com.techpulse.gateway.generated.DgsConstants;
import com.techpulse.gateway.generated.types.SchemaVersion;
import com.techpulse.gateway.generated.types.Technology;
import com.techpulse.gateway.generated.types.TrendSummary;
import com.techpulse.gateway.generated.types.TrendingNowResult;
import com.techpulse.gateway.generated.types.TrendingTech;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.proto.catalog.CatalogServiceGrpc;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.SearchEntitiesRequest;
import com.techpulse.proto.catalog.SearchEntitiesResponse;
import com.techpulse.proto.catalog.SearchHit;
import com.techpulse.proto.common.RequestContext;
import com.techpulse.proto.trend.BatchGetTrendSummaryRequest;
import com.techpulse.proto.trend.BatchGetTrendSummaryResponse;
import com.techpulse.proto.trend.TrendServiceGrpc;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;

@DgsComponent
public class TrendingNowDatafetcher {
    private final InternalGrpcClients grpcClients;
    private final CatalogServiceGrpc.CatalogServiceBlockingStub catalogServiceStub;
    private final TrendServiceGrpc.TrendServiceBlockingStub trendServiceStub;

    @Autowired
    public TrendingNowDatafetcher(InternalGrpcClients grpcClients) {
        this.grpcClients = grpcClients;
        this.catalogServiceStub = null;
        this.trendServiceStub = null;
    }

    TrendingNowDatafetcher(
            CatalogServiceGrpc.CatalogServiceBlockingStub catalogServiceStub,
            TrendServiceGrpc.TrendServiceBlockingStub trendServiceStub) {
        this.grpcClients = null;
        this.catalogServiceStub = catalogServiceStub;
        this.trendServiceStub = trendServiceStub;
    }

    @DgsData(parentType = DgsConstants.QUERY_TYPE, field = DgsConstants.QUERY.TrendingNow)
    public TrendingNowResult trendingNow(
            @InputArgument("category") String category, @InputArgument("limit") Integer limit) {
        int effectiveLimit = (limit != null) ? limit : 10;
        RequestContext context =
                RequestContext.newBuilder().setRequestId(UUID.randomUUID().toString()).build();

        // 1. Fetch a broad candidate pool from the catalog (sorted by quality_score DESC).
        //    With 5k+ entities a small multiple of effectiveLimit gives a biased sample;
        //    use a fixed floor of 500 so that high-trend entities not in the top-N by
        //    quality score still get considered.  Trend-signal re-ranking then picks the
        //    true top-N by momentum+breakout.
        int candidateLimit = Math.max(effectiveLimit * 5, 500);
        SearchEntitiesRequest.Builder searchBuilder =
                SearchEntitiesRequest.newBuilder()
                        .setQuery("")
                        .setLimit(candidateLimit)
                        .setContext(context);
        SearchEntitiesResponse searchResponse =
                getCatalogStub().searchEntities(searchBuilder.build());

        // Dedup by canonical name — entity resolution may produce multiple UUIDs for
        // the same canonical name. Keep the highest quality_score cluster per name.
        List<SearchHit> candidates =
                searchResponse.getResultsList().stream()
                        .collect(
                                Collectors.toMap(
                                        hit ->
                                                hit.getEntity()
                                                        .getCanonicalName()
                                                        .toLowerCase(java.util.Locale.ROOT),
                                        Function.identity(),
                                        (a, b) ->
                                                a.getEntity().getQualityScore()
                                                                >= b.getEntity().getQualityScore()
                                                        ? a
                                                        : b))
                        .values()
                        .stream()
                        .toList();

        // 2. Apply category filter if provided (match against category_ref.key or deprecated
        // category).
        if (category != null && !category.isEmpty()) {
            candidates =
                    candidates.stream()
                            .filter(
                                    hit -> {
                                        Entity e = hit.getEntity();
                                        String catKey =
                                                e.getCategoryRef().getKey().isEmpty()
                                                        ? e.getCategory()
                                                        : e.getCategoryRef().getKey();
                                        return category.equals(catKey);
                                    })
                            .toList();
        }

        if (candidates.isEmpty()) {
            TrendingNowResult result = new TrendingNowResult();
            result.setItems(List.of());
            result.setSchemaVersion(buildSchemaVersion());
            return result;
        }

        // 3. Fetch trend summaries for the candidate entity IDs.
        List<String> entityIds = candidates.stream().map(hit -> hit.getEntity().getId()).toList();
        BatchGetTrendSummaryResponse trendResponse =
                getTrendStub()
                        .batchGetTrendSummary(
                                BatchGetTrendSummaryRequest.newBuilder()
                                        .addAllEntityIds(entityIds)
                                        .setContext(context)
                                        .build());

        Map<String, com.techpulse.proto.trend.TrendSummary> trendById =
                trendResponse.getSummariesList().stream()
                        .collect(
                                Collectors.toMap(
                                        com.techpulse.proto.trend.TrendSummary::getEntityId,
                                        Function.identity(),
                                        (a, b) -> a));

        // 4. Build scored list, sort by composite trend score descending, take top N.
        // Composite = 0.4 * growth + 0.4 * momentum + 0.2 * breakout
        //   growth    — recent 2-week avg vs. prior 4-week avg (acceleration signal)
        //   momentum  — exponentially-weighted slope on log-scale (sustained trend)
        //   breakout  — statistical spike vs. entity's own history (novelty signal)
        // Entities with no trend data fall back to 0.0 so they rank below any
        // entity with real signal.
        List<TrendingTech> ranked =
                candidates.stream()
                        .map(
                                hit -> {
                                    Entity entity = hit.getEntity();
                                    com.techpulse.proto.trend.TrendSummary protoTrend =
                                            trendById.get(entity.getId());

                                    Technology tech = mapEntity(entity);
                                    TrendSummary gqlTrend = mapTrendSummary(protoTrend);
                                    tech.setTrendSummary(gqlTrend);

                                    double score =
                                            (protoTrend != null)
                                                    ? 0.4 * protoTrend.getGrowthScore()
                                                            + 0.4 * protoTrend.getMomentumScore()
                                                            + 0.2 * protoTrend.getBreakoutScore()
                                                    : 0.0;

                                    TrendingTech tt = new TrendingTech();
                                    tt.setTechnology(tech);
                                    tt.setTrendSummary(gqlTrend);
                                    tt.setRank(0); // placeholder; assigned after sort
                                    return Map.entry(score, tt);
                                })
                        .sorted(
                                Comparator.<Map.Entry<Double, TrendingTech>, Double>comparing(
                                                Map.Entry::getKey)
                                        .reversed())
                        .limit(effectiveLimit)
                        .map(Map.Entry::getValue)
                        .toList();

        // Assign 1-based ranks.
        List<TrendingTech> items = new java.util.ArrayList<>(ranked);
        for (int i = 0; i < items.size(); i++) {
            items.get(i).setRank(i + 1);
        }

        TrendingNowResult result = new TrendingNowResult();
        result.setItems(items);
        result.setSchemaVersion(buildSchemaVersion());
        return result;
    }

    private CatalogServiceGrpc.CatalogServiceBlockingStub getCatalogStub() {
        return grpcClients != null ? grpcClients.getCatalogServiceStub() : catalogServiceStub;
    }

    private TrendServiceGrpc.TrendServiceBlockingStub getTrendStub() {
        return grpcClients != null ? grpcClients.getTrendServiceStub() : trendServiceStub;
    }

    private static Technology mapEntity(Entity entity) {
        Technology tech = new Technology();
        tech.setId(entity.getId());
        tech.setName(entity.getCanonicalName());
        tech.setCanonicalName(
                entity.getCanonicalName().isEmpty() ? entity.getId() : entity.getCanonicalName());
        tech.setAliases(entity.getAliasesList());
        tech.setCategory(
                entity.getCategoryRef().getKey().isEmpty()
                        ? entity.getCategory()
                        : entity.getCategoryRef().getKey());
        tech.setMaturity(
                entity.getMaturityRef().getKey().isEmpty()
                        ? entity.getMaturity()
                        : entity.getMaturityRef().getKey());
        tech.setQualityScore((double) entity.getQualityScore());
        tech.setDescription(entity.getDescription());
        return tech;
    }

    private static TrendSummary mapTrendSummary(com.techpulse.proto.trend.TrendSummary protoTrend) {
        TrendSummary ts = new TrendSummary();
        if (protoTrend != null) {
            ts.setMomentumScore((double) protoTrend.getMomentumScore());
            ts.setBreakoutScore((double) protoTrend.getBreakoutScore());
            ts.setFreshnessScore((double) protoTrend.getFreshnessScore());
            ts.setGrowthScore((double) protoTrend.getGrowthScore());
        }
        return ts;
    }

    private static SchemaVersion buildSchemaVersion() {
        SchemaVersion sv = new SchemaVersion();
        sv.setVersion("v1");
        sv.setActiveFeatureSet("v1");
        sv.setActiveTaxonomyVersion("default");
        return sv;
    }
}

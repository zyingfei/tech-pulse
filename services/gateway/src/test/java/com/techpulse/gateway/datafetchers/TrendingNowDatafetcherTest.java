package com.techpulse.gateway.datafetchers;

import static org.assertj.core.api.Assertions.assertThat;

import com.techpulse.gateway.generated.types.TrendingNowResult;
import com.techpulse.gateway.generated.types.TrendingTech;
import com.techpulse.proto.catalog.CatalogServiceGrpc;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.SearchEntitiesRequest;
import com.techpulse.proto.catalog.SearchEntitiesResponse;
import com.techpulse.proto.catalog.SearchHit;
import com.techpulse.proto.trend.BatchGetTrendSummaryRequest;
import com.techpulse.proto.trend.BatchGetTrendSummaryResponse;
import com.techpulse.proto.trend.TrendServiceGrpc;
import com.techpulse.proto.trend.TrendSummary;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class TrendingNowDatafetcherTest {
    private ManagedChannel catalogChannel;
    private ManagedChannel trendChannel;
    private Server catalogServer;
    private Server trendServer;

    @AfterEach
    void tearDown() {
        if (catalogChannel != null) catalogChannel.shutdownNow();
        if (trendChannel != null) trendChannel.shutdownNow();
        if (catalogServer != null) catalogServer.shutdownNow();
        if (trendServer != null) trendServer.shutdownNow();
    }

    @Test
    void returnsSortedByMomentumPlusBreakoutScore() throws Exception {
        List<Entity> entities =
                List.of(
                        entity("alpha", "Alpha", "languages"),
                        entity("beta", "Beta", "languages"),
                        entity("gamma", "Gamma", "infrastructure"));

        List<TrendSummary> summaries =
                List.of(
                        trendSummary("alpha", 0.1f, 0.2f), // combined 0.3
                        trendSummary("beta", 0.8f, 0.5f), // combined 1.3
                        trendSummary("gamma", 0.4f, 0.6f)); // combined 1.0

        TrendingNowDatafetcher fetcher = buildFetcher(entities, summaries);
        TrendingNowResult result = fetcher.trendingNow(null, 10);

        assertThat(result.getItems()).hasSize(3);
        assertThat(result.getItems().get(0).getTechnology().getId()).isEqualTo("beta");
        assertThat(result.getItems().get(1).getTechnology().getId()).isEqualTo("gamma");
        assertThat(result.getItems().get(2).getTechnology().getId()).isEqualTo("alpha");

        // Verify 1-based ranks.
        assertThat(result.getItems().get(0).getRank()).isEqualTo(1);
        assertThat(result.getItems().get(1).getRank()).isEqualTo(2);
        assertThat(result.getItems().get(2).getRank()).isEqualTo(3);
    }

    @Test
    void categoryFilterExcludesNonMatchingEntities() throws Exception {
        List<Entity> entities =
                List.of(
                        entity("rust", "Rust", "languages"),
                        entity("k8s", "Kubernetes", "infrastructure"),
                        entity("go", "Go", "languages"));

        List<TrendSummary> summaries =
                List.of(
                        trendSummary("rust", 0.5f, 0.5f),
                        trendSummary("k8s", 0.9f, 0.9f),
                        trendSummary("go", 0.6f, 0.4f));

        TrendingNowDatafetcher fetcher = buildFetcher(entities, summaries);
        TrendingNowResult result = fetcher.trendingNow("languages", 10);

        assertThat(result.getItems()).hasSize(2);
        assertThat(result.getItems().stream().map(t -> t.getTechnology().getId()).toList())
                .containsExactly("rust", "go");
    }

    @Test
    void respectsLimitParameter() throws Exception {
        List<Entity> entities =
                List.of(
                        entity("a", "A", "languages"),
                        entity("b", "B", "languages"),
                        entity("c", "C", "languages"));

        List<TrendSummary> summaries =
                List.of(
                        trendSummary("a", 0.9f, 0.9f),
                        trendSummary("b", 0.5f, 0.5f),
                        trendSummary("c", 0.1f, 0.1f));

        TrendingNowDatafetcher fetcher = buildFetcher(entities, summaries);
        TrendingNowResult result = fetcher.trendingNow(null, 2);

        assertThat(result.getItems()).hasSize(2);
        assertThat(result.getItems().get(0).getTechnology().getId()).isEqualTo("a");
        assertThat(result.getItems().get(1).getTechnology().getId()).isEqualTo("b");
    }

    @Test
    void trendSummaryFieldsAreMappedCorrectly() throws Exception {
        List<Entity> entities = List.of(entity("x", "X", "languages"));
        List<TrendSummary> summaries =
                List.of(
                        TrendSummary.newBuilder()
                                .setEntityId("x")
                                .setMomentumScore(0.75f)
                                .setBreakoutScore(0.25f)
                                .setFreshnessScore(0.5f)
                                .setGrowthScore(0.6f)
                                .build());

        TrendingNowDatafetcher fetcher = buildFetcher(entities, summaries);
        TrendingNowResult result = fetcher.trendingNow(null, 10);

        TrendingTech item = result.getItems().get(0);
        assertThat(item.getTrendSummary().getMomentumScore()).isEqualTo((double) 0.75f);
        assertThat(item.getTrendSummary().getBreakoutScore()).isEqualTo((double) 0.25f);
        assertThat(item.getTrendSummary().getFreshnessScore()).isEqualTo((double) 0.5f);
        assertThat(item.getTrendSummary().getGrowthScore()).isEqualTo((double) 0.6f);
    }

    // --- helpers ---

    private TrendingNowDatafetcher buildFetcher(List<Entity> entities, List<TrendSummary> summaries)
            throws Exception {
        String catalogName = InProcessServerBuilder.generateName();
        catalogServer =
                InProcessServerBuilder.forName(catalogName)
                        .directExecutor()
                        .addService(new FakeCatalogService(entities))
                        .build()
                        .start();
        catalogChannel = InProcessChannelBuilder.forName(catalogName).directExecutor().build();

        String trendName = InProcessServerBuilder.generateName();
        trendServer =
                InProcessServerBuilder.forName(trendName)
                        .directExecutor()
                        .addService(new FakeTrendService(summaries))
                        .build()
                        .start();
        trendChannel = InProcessChannelBuilder.forName(trendName).directExecutor().build();

        return new TrendingNowDatafetcher(
                CatalogServiceGrpc.newBlockingStub(catalogChannel),
                TrendServiceGrpc.newBlockingStub(trendChannel));
    }

    private static Entity entity(String id, String name, String category) {
        return Entity.newBuilder()
                .setId(id)
                .setCanonicalName(name)
                .setCategory(category)
                .setQualityScore(0.9f)
                .build();
    }

    private static TrendSummary trendSummary(String entityId, float momentum, float breakout) {
        return TrendSummary.newBuilder()
                .setEntityId(entityId)
                .setMomentumScore(momentum)
                .setBreakoutScore(breakout)
                .build();
    }

    private static class FakeCatalogService extends CatalogServiceGrpc.CatalogServiceImplBase {
        private final List<Entity> entities;

        FakeCatalogService(List<Entity> entities) {
            this.entities = entities;
        }

        @Override
        public void searchEntities(
                SearchEntitiesRequest request,
                StreamObserver<SearchEntitiesResponse> responseObserver) {
            SearchEntitiesResponse.Builder builder =
                    SearchEntitiesResponse.newBuilder().setTotalCount(entities.size());
            for (Entity entity : entities) {
                builder.addResults(SearchHit.newBuilder().setEntity(entity).build());
            }
            responseObserver.onNext(builder.build());
            responseObserver.onCompleted();
        }
    }

    private static class FakeTrendService extends TrendServiceGrpc.TrendServiceImplBase {
        private final List<TrendSummary> summaries;

        FakeTrendService(List<TrendSummary> summaries) {
            this.summaries = summaries;
        }

        @Override
        public void batchGetTrendSummary(
                BatchGetTrendSummaryRequest request,
                StreamObserver<BatchGetTrendSummaryResponse> responseObserver) {
            BatchGetTrendSummaryResponse.Builder builder =
                    BatchGetTrendSummaryResponse.newBuilder();
            for (TrendSummary summary : summaries) {
                if (request.getEntityIdsList().contains(summary.getEntityId())) {
                    builder.addSummaries(summary);
                }
            }
            responseObserver.onNext(builder.build());
            responseObserver.onCompleted();
        }
    }
}

package com.techpulse.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.netflix.graphql.dgs.DgsQueryExecutor;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.proto.catalog.CatalogServiceGrpc;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.SearchEntitiesRequest;
import com.techpulse.proto.catalog.SearchEntitiesResponse;
import com.techpulse.proto.catalog.SearchHit;
import com.techpulse.proto.recommendation.RankCandidatesRequest;
import com.techpulse.proto.recommendation.RankCandidatesResponse;
import com.techpulse.proto.recommendation.Recommendation;
import com.techpulse.proto.recommendation.RecommendationServiceGrpc;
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
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;

@SpringBootTest(classes = Application.class, properties = "grpc.server.port=0")
class TrendingNowGraphQlTest {
    @Autowired private DgsQueryExecutor dgsQueryExecutor;

    @MockBean private InternalGrpcClients internalGrpcClients;

    private ManagedChannel catalogChannel;
    private ManagedChannel trendChannel;
    private ManagedChannel recChannel;
    private Server catalogServer;
    private Server trendServer;
    private Server recServer;

    @BeforeEach
    void setUp() throws Exception {
        // Catalog service
        String catalogName = InProcessServerBuilder.generateName();
        catalogServer =
                InProcessServerBuilder.forName(catalogName)
                        .directExecutor()
                        .addService(
                                new CatalogServiceGrpc.CatalogServiceImplBase() {
                                    @Override
                                    public void searchEntities(
                                            SearchEntitiesRequest request,
                                            StreamObserver<SearchEntitiesResponse>
                                                    responseObserver) {
                                        Entity react =
                                                Entity.newBuilder()
                                                        .setId("react")
                                                        .setCanonicalName("React")
                                                        .addAliases("reactjs")
                                                        .setCategory("frontend")
                                                        .setMaturity("mature")
                                                        .setQualityScore(0.92f)
                                                        .build();
                                        Entity vue =
                                                Entity.newBuilder()
                                                        .setId("vue")
                                                        .setCanonicalName("Vue.js")
                                                        .setCategory("frontend")
                                                        .setMaturity("growing")
                                                        .setQualityScore(0.88f)
                                                        .build();
                                        responseObserver.onNext(
                                                SearchEntitiesResponse.newBuilder()
                                                        .setTotalCount(2)
                                                        .addResults(
                                                                SearchHit.newBuilder()
                                                                        .setEntity(react)
                                                                        .build())
                                                        .addResults(
                                                                SearchHit.newBuilder()
                                                                        .setEntity(vue)
                                                                        .build())
                                                        .build());
                                        responseObserver.onCompleted();
                                    }
                                })
                        .build()
                        .start();
        catalogChannel = InProcessChannelBuilder.forName(catalogName).directExecutor().build();
        when(internalGrpcClients.getCatalogServiceStub())
                .thenReturn(CatalogServiceGrpc.newBlockingStub(catalogChannel));

        // Trend service
        String trendName = InProcessServerBuilder.generateName();
        trendServer =
                InProcessServerBuilder.forName(trendName)
                        .directExecutor()
                        .addService(
                                new TrendServiceGrpc.TrendServiceImplBase() {
                                    @Override
                                    public void batchGetTrendSummary(
                                            BatchGetTrendSummaryRequest request,
                                            StreamObserver<BatchGetTrendSummaryResponse>
                                                    responseObserver) {
                                        responseObserver.onNext(
                                                BatchGetTrendSummaryResponse.newBuilder()
                                                        .addSummaries(
                                                                TrendSummary.newBuilder()
                                                                        .setEntityId("react")
                                                                        .setMomentumScore(0.6f)
                                                                        .setBreakoutScore(0.3f)
                                                                        .setFreshnessScore(0.5f)
                                                                        .setGrowthScore(0.4f)
                                                                        .build())
                                                        .addSummaries(
                                                                TrendSummary.newBuilder()
                                                                        .setEntityId("vue")
                                                                        .setMomentumScore(0.9f)
                                                                        .setBreakoutScore(0.7f)
                                                                        .setFreshnessScore(0.8f)
                                                                        .setGrowthScore(0.6f)
                                                                        .build())
                                                        .build());
                                        responseObserver.onCompleted();
                                    }
                                })
                        .build()
                        .start();
        trendChannel = InProcessChannelBuilder.forName(trendName).directExecutor().build();
        when(internalGrpcClients.getTrendServiceStub())
                .thenReturn(TrendServiceGrpc.newBlockingStub(trendChannel));

        // Recommendation service — returns entities ranked: vue > react
        String recName = InProcessServerBuilder.generateName();
        recServer =
                InProcessServerBuilder.forName(recName)
                        .directExecutor()
                        .addService(
                                new RecommendationServiceGrpc.RecommendationServiceImplBase() {
                                    @Override
                                    public void rankCandidates(
                                            RankCandidatesRequest request,
                                            StreamObserver<RankCandidatesResponse>
                                                    responseObserver) {
                                        // Vue scores higher than React
                                        RankCandidatesResponse.Builder builder =
                                                RankCandidatesResponse.newBuilder();
                                        for (String id : request.getEntityIdsList()) {
                                            float score = "vue".equals(id) ? 1.6f : 0.9f;
                                            builder.addRankedResults(
                                                    Recommendation.newBuilder()
                                                            .setEntityId(id)
                                                            .setScore(score)
                                                            .build());
                                        }
                                        // Sort by score descending
                                        List<Recommendation> sorted =
                                                builder.getRankedResultsList().stream()
                                                        .sorted(
                                                                (a, b) ->
                                                                        Float.compare(
                                                                                b.getScore(),
                                                                                a.getScore()))
                                                        .toList();
                                        responseObserver.onNext(
                                                RankCandidatesResponse.newBuilder()
                                                        .addAllRankedResults(sorted)
                                                        .build());
                                        responseObserver.onCompleted();
                                    }
                                })
                        .build()
                        .start();
        recChannel = InProcessChannelBuilder.forName(recName).directExecutor().build();
        when(internalGrpcClients.getRecommendationServiceStub())
                .thenReturn(RecommendationServiceGrpc.newBlockingStub(recChannel));
    }

    @AfterEach
    void tearDown() {
        if (catalogChannel != null) catalogChannel.shutdownNow();
        if (trendChannel != null) trendChannel.shutdownNow();
        if (recChannel != null) recChannel.shutdownNow();
        if (catalogServer != null) catalogServer.shutdownNow();
        if (trendServer != null) trendServer.shutdownNow();
        if (recServer != null) recServer.shutdownNow();
    }

    @Test
    void trendingNowQueryReturnsSortedResultsThroughGateway() {
        var executionResult =
                dgsQueryExecutor.execute(
                        """
            query {
              trendingNow(limit: 10) {
                items {
                  technology {
                    id
                    canonicalName
                    category
                  }
                  trendSummary {
                    momentumScore
                    breakoutScore
                  }
                  rank
                }
                schemaVersion {
                  version
                }
              }
            }
            """);

        assertThat(executionResult.getErrors()).isEmpty();

        @SuppressWarnings("unchecked")
        Map<String, Object> trendingNow =
                (Map<String, Object>)
                        ((Map<String, Object>) executionResult.getData()).get("trendingNow");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) trendingNow.get("items");
        assertThat(items).hasSize(2);

        // Vue should be first (0.9 + 0.7 = 1.6) > React (0.6 + 0.3 = 0.9)
        @SuppressWarnings("unchecked")
        Map<String, Object> firstTech = (Map<String, Object>) items.get(0).get("technology");
        assertThat(firstTech.get("id")).isEqualTo("vue");
        assertThat(items.get(0).get("rank")).isEqualTo(1);

        @SuppressWarnings("unchecked")
        Map<String, Object> secondTech = (Map<String, Object>) items.get(1).get("technology");
        assertThat(secondTech.get("id")).isEqualTo("react");
        assertThat(items.get(1).get("rank")).isEqualTo(2);

        @SuppressWarnings("unchecked")
        Map<String, Object> schemaVersion = (Map<String, Object>) trendingNow.get("schemaVersion");
        assertThat(schemaVersion.get("version")).isEqualTo("v1");
    }
}

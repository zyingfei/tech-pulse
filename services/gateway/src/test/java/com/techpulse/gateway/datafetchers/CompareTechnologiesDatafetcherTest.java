package com.techpulse.gateway.datafetchers;

import static org.assertj.core.api.Assertions.assertThat;

import com.techpulse.gateway.generated.types.CompareTechnologiesResult;
import com.techpulse.gateway.generated.types.Technology;
import com.techpulse.proto.catalog.BatchEntityResponse;
import com.techpulse.proto.catalog.BatchGetEntitiesRequest;
import com.techpulse.proto.catalog.CatalogServiceGrpc;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.graph.BatchGetGraphSummaryRequest;
import com.techpulse.proto.graph.BatchGetGraphSummaryResponse;
import com.techpulse.proto.graph.GraphServiceGrpc;
import com.techpulse.proto.graph.GraphSummary;
import com.techpulse.proto.registry.TaxonomyRef;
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

class CompareTechnologiesDatafetcherTest {
    private ManagedChannel channel;
    private Server server;

    @AfterEach
    void tearDown() {
        if (channel != null) {
            channel.shutdownNow();
        }
        if (server != null) {
            server.shutdownNow();
        }
    }

    @Test
    void composesEntityTrendAndGraphForRequestedIds() throws Exception {
        String serverName = InProcessServerBuilder.generateName();
        server =
                InProcessServerBuilder.forName(serverName)
                        .directExecutor()
                        .addService(
                                new CatalogServiceGrpc.CatalogServiceImplBase() {
                                    @Override
                                    public void batchGetEntities(
                                            BatchGetEntitiesRequest request,
                                            StreamObserver<BatchEntityResponse> responseObserver) {
                                        Entity react =
                                                Entity.newBuilder()
                                                        .setId("react")
                                                        .setCanonicalName("React")
                                                        .addAliases("reactjs")
                                                        .setCategoryRef(
                                                                TaxonomyRef.newBuilder()
                                                                        .setKey("frontend")
                                                                        .build())
                                                        .setMaturityRef(
                                                                TaxonomyRef.newBuilder()
                                                                        .setKey("mature")
                                                                        .build())
                                                        .setQualityScore(0.92f)
                                                        .setHomepageUrl("https://react.dev")
                                                        .build();
                                        Entity vue =
                                                Entity.newBuilder()
                                                        .setId("vue")
                                                        .setCanonicalName("Vue.js")
                                                        .setCategoryRef(
                                                                TaxonomyRef.newBuilder()
                                                                        .setKey("frontend")
                                                                        .build())
                                                        .setMaturityRef(
                                                                TaxonomyRef.newBuilder()
                                                                        .setKey("growing")
                                                                        .build())
                                                        .setQualityScore(0.86f)
                                                        .build();
                                        responseObserver.onNext(
                                                BatchEntityResponse.newBuilder()
                                                        .addEntities(react)
                                                        .addEntities(vue)
                                                        .addMissingIds("ghost")
                                                        .build());
                                        responseObserver.onCompleted();
                                    }
                                })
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
                                                                        .setBreakoutScore(0.4f)
                                                                        .setMomentumScore(0.7f)
                                                                        .setFreshnessScore(0.6f)
                                                                        .setGrowthScore(0.5f)
                                                                        .build())
                                                        .addSummaries(
                                                                TrendSummary.newBuilder()
                                                                        .setEntityId("vue")
                                                                        .setBreakoutScore(0.3f)
                                                                        .setMomentumScore(0.6f)
                                                                        .build())
                                                        .build());
                                        responseObserver.onCompleted();
                                    }
                                })
                        .addService(
                                new GraphServiceGrpc.GraphServiceImplBase() {
                                    @Override
                                    public void batchGetGraphSummary(
                                            BatchGetGraphSummaryRequest request,
                                            StreamObserver<BatchGetGraphSummaryResponse>
                                                    responseObserver) {
                                        responseObserver.onNext(
                                                BatchGetGraphSummaryResponse.newBuilder()
                                                        .addSummaries(
                                                                GraphSummary.newBuilder()
                                                                        .setEntityId("react")
                                                                        .setPagerank(0.18f)
                                                                        .setBridgeScore(0.21f)
                                                                        .setCommunityId(
                                                                                "frontend-core")
                                                                        .setRelatedCount(42)
                                                                        .build())
                                                        .addSummaries(
                                                                GraphSummary.newBuilder()
                                                                        .setEntityId("vue")
                                                                        .setPagerank(0.11f)
                                                                        .setRelatedCount(25)
                                                                        .build())
                                                        .build());
                                        responseObserver.onCompleted();
                                    }
                                })
                        .build()
                        .start();

        channel = InProcessChannelBuilder.forName(serverName).directExecutor().build();
        CompareTechnologiesDatafetcher fetcher =
                new CompareTechnologiesDatafetcher(
                        CatalogServiceGrpc.newBlockingStub(channel),
                        TrendServiceGrpc.newBlockingStub(channel),
                        GraphServiceGrpc.newBlockingStub(channel));

        CompareTechnologiesResult result =
                fetcher.compareTechnologies(List.of("react", "vue", "ghost"));

        assertThat(result.getMissingIds()).containsExactly("ghost");
        assertThat(result.getSchemaVersion().getVersion()).isEqualTo("v1");
        assertThat(result.getItems()).hasSize(2);

        Technology first = result.getItems().get(0);
        assertThat(first.getId()).isEqualTo("react");
        assertThat(first.getCanonicalName()).isEqualTo("React");
        assertThat(first.getAliases()).containsExactly("reactjs");
        assertThat(first.getCategory()).isEqualTo("frontend");
        assertThat(first.getMaturity()).isEqualTo("mature");
        assertThat(first.getHomepageUrl()).isEqualTo("https://react.dev");
        assertThat(first.getQualityScore())
                .isEqualTo(0.92, org.assertj.core.data.Offset.offset(1e-6));
        assertThat(first.getTrendSummary().getMomentumScore())
                .isEqualTo(0.7, org.assertj.core.data.Offset.offset(1e-6));
        assertThat(first.getGraphSummary().getCommunityId()).isEqualTo("frontend-core");
        assertThat(first.getGraphSummary().getRelatedCount()).isEqualTo(42);

        Technology second = result.getItems().get(1);
        assertThat(second.getId()).isEqualTo("vue");
        assertThat(second.getMaturity()).isEqualTo("growing");
        assertThat(second.getTrendSummary().getBreakoutScore())
                .isEqualTo(0.3, org.assertj.core.data.Offset.offset(1e-6));
    }

    @Test
    void emptyIdsReturnsEmptyResultWithoutCallingDownstreams() {
        CompareTechnologiesDatafetcher fetcher =
                new CompareTechnologiesDatafetcher(null, null, null);

        CompareTechnologiesResult result = fetcher.compareTechnologies(List.of());

        assertThat(result.getItems()).isEmpty();
        assertThat(result.getMissingIds()).isEmpty();
        assertThat(result.getSchemaVersion()).isNotNull();
    }

    @Test
    void duplicateIdsAreDeduped() throws Exception {
        String serverName = InProcessServerBuilder.generateName();
        server =
                InProcessServerBuilder.forName(serverName)
                        .directExecutor()
                        .addService(
                                new CatalogServiceGrpc.CatalogServiceImplBase() {
                                    @Override
                                    public void batchGetEntities(
                                            BatchGetEntitiesRequest request,
                                            StreamObserver<BatchEntityResponse> responseObserver) {
                                        assertThat(request.getIdsList()).containsExactly("react");
                                        responseObserver.onNext(
                                                BatchEntityResponse.newBuilder()
                                                        .addEntities(
                                                                Entity.newBuilder()
                                                                        .setId("react")
                                                                        .setCanonicalName("React")
                                                                        .build())
                                                        .build());
                                        responseObserver.onCompleted();
                                    }
                                })
                        .addService(
                                new TrendServiceGrpc.TrendServiceImplBase() {
                                    @Override
                                    public void batchGetTrendSummary(
                                            BatchGetTrendSummaryRequest request,
                                            StreamObserver<BatchGetTrendSummaryResponse>
                                                    responseObserver) {
                                        responseObserver.onNext(
                                                BatchGetTrendSummaryResponse.getDefaultInstance());
                                        responseObserver.onCompleted();
                                    }
                                })
                        .addService(
                                new GraphServiceGrpc.GraphServiceImplBase() {
                                    @Override
                                    public void batchGetGraphSummary(
                                            BatchGetGraphSummaryRequest request,
                                            StreamObserver<BatchGetGraphSummaryResponse>
                                                    responseObserver) {
                                        responseObserver.onNext(
                                                BatchGetGraphSummaryResponse.getDefaultInstance());
                                        responseObserver.onCompleted();
                                    }
                                })
                        .build()
                        .start();
        channel = InProcessChannelBuilder.forName(serverName).directExecutor().build();
        CompareTechnologiesDatafetcher fetcher =
                new CompareTechnologiesDatafetcher(
                        CatalogServiceGrpc.newBlockingStub(channel),
                        TrendServiceGrpc.newBlockingStub(channel),
                        GraphServiceGrpc.newBlockingStub(channel));

        CompareTechnologiesResult result = fetcher.compareTechnologies(List.of("react", "react"));

        assertThat(result.getItems()).hasSize(1);
        assertThat(result.getItems().get(0).getId()).isEqualTo("react");
    }
}

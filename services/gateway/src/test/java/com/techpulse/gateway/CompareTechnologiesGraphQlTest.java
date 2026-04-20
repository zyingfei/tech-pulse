package com.techpulse.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.netflix.graphql.dgs.DgsQueryExecutor;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.proto.catalog.BatchEntityResponse;
import com.techpulse.proto.catalog.BatchGetEntitiesRequest;
import com.techpulse.proto.catalog.CatalogServiceGrpc;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.graph.BatchGetGraphSummaryRequest;
import com.techpulse.proto.graph.BatchGetGraphSummaryResponse;
import com.techpulse.proto.graph.GraphServiceGrpc;
import com.techpulse.proto.graph.GraphSummary;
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
class CompareTechnologiesGraphQlTest {
    @Autowired private DgsQueryExecutor dgsQueryExecutor;

    @MockBean private InternalGrpcClients internalGrpcClients;

    private ManagedChannel channel;
    private Server server;

    @BeforeEach
    void setUp() throws Exception {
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
                                        responseObserver.onNext(
                                                BatchEntityResponse.newBuilder()
                                                        .addEntities(
                                                                Entity.newBuilder()
                                                                        .setId("react")
                                                                        .setCanonicalName("React")
                                                                        .addAliases("reactjs")
                                                                        .build())
                                                        .addEntities(
                                                                Entity.newBuilder()
                                                                        .setId("vue")
                                                                        .setCanonicalName("Vue.js")
                                                                        .build())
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
                                                                        .setMomentumScore(0.7f)
                                                                        .build())
                                                        .addSummaries(
                                                                TrendSummary.newBuilder()
                                                                        .setEntityId("vue")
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
        when(internalGrpcClients.getCatalogServiceStub())
                .thenReturn(CatalogServiceGrpc.newBlockingStub(channel));
        when(internalGrpcClients.getTrendServiceStub())
                .thenReturn(TrendServiceGrpc.newBlockingStub(channel));
        when(internalGrpcClients.getGraphServiceStub())
                .thenReturn(GraphServiceGrpc.newBlockingStub(channel));
    }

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
    void compareTechnologiesReturnsComposedTrendAndGraphData() {
        var executionResult =
                dgsQueryExecutor.execute(
                        """
            query {
              compareTechnologies(ids: ["react", "vue", "ghost"]) {
                items {
                  id
                  canonicalName
                  aliases
                  trendSummary { momentumScore }
                  graphSummary { pagerank relatedCount }
                }
                missingIds
                schemaVersion { version }
              }
            }
            """);

        assertThat(executionResult.getErrors()).isEmpty();

        @SuppressWarnings("unchecked")
        Map<String, Object> compare =
                (Map<String, Object>)
                        ((Map<String, Object>) executionResult.getData())
                                .get("compareTechnologies");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) compare.get("items");
        assertThat(items).hasSize(2);
        assertThat(items.get(0).get("id")).isEqualTo("react");
        assertThat(items.get(1).get("id")).isEqualTo("vue");

        @SuppressWarnings("unchecked")
        Map<String, Object> reactTrend = (Map<String, Object>) items.get(0).get("trendSummary");
        assertThat(((Number) reactTrend.get("momentumScore")).doubleValue())
                .isCloseTo(0.7, org.assertj.core.data.Offset.offset(1e-6));

        @SuppressWarnings("unchecked")
        Map<String, Object> reactGraph = (Map<String, Object>) items.get(0).get("graphSummary");
        assertThat(reactGraph.get("relatedCount")).isEqualTo(42);

        @SuppressWarnings("unchecked")
        List<String> missingIds = (List<String>) compare.get("missingIds");
        assertThat(missingIds).containsExactly("ghost");

        @SuppressWarnings("unchecked")
        Map<String, Object> schemaVersion = (Map<String, Object>) compare.get("schemaVersion");
        assertThat(schemaVersion.get("version")).isEqualTo("v1");
    }
}

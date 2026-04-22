package com.techpulse.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.google.protobuf.Timestamp;
import com.netflix.graphql.dgs.DgsQueryExecutor;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.proto.catalog.BatchEntityResponse;
import com.techpulse.proto.catalog.BatchGetEntitiesRequest;
import com.techpulse.proto.catalog.CatalogServiceGrpc;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.common.ResponseMetadata;
import com.techpulse.proto.graph.BatchGetGraphSummaryRequest;
import com.techpulse.proto.graph.BatchGetGraphSummaryResponse;
import com.techpulse.proto.graph.GraphServiceGrpc;
import com.techpulse.proto.recommendation.DiscoverTechnologiesRequest;
import com.techpulse.proto.recommendation.DiscoverTechnologiesResponse;
import com.techpulse.proto.recommendation.Recommendation;
import com.techpulse.proto.recommendation.RecommendationServiceGrpc;
import com.techpulse.proto.registry.FeatureRef;
import com.techpulse.proto.registry.PolicyRef;
import com.techpulse.proto.registry.ReasonRef;
import com.techpulse.proto.trend.BatchGetTrendSummaryRequest;
import com.techpulse.proto.trend.BatchGetTrendSummaryResponse;
import com.techpulse.proto.trend.TrendServiceGrpc;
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
class DiscoverTechnologiesGraphQlTest {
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
                                new RecommendationServiceGrpc.RecommendationServiceImplBase() {
                                    @Override
                                    public void discoverTechnologies(
                                            DiscoverTechnologiesRequest request,
                                            StreamObserver<DiscoverTechnologiesResponse>
                                                    responseObserver) {
                                        responseObserver.onNext(
                                                DiscoverTechnologiesResponse.newBuilder()
                                                        .addRecommendations(
                                                                Recommendation.newBuilder()
                                                                        .setEntityId("python")
                                                                        .setRank(1)
                                                                        .setScore(0.91f)
                                                                        .addReasonRefs(
                                                                                ReasonRef.newBuilder()
                                                                                        .setKey("trending"))
                                                                        .addReasonRefs(
                                                                                ReasonRef.newBuilder()
                                                                                        .setKey("graph_neighbor"))
                                                                        .addReasonRefs(
                                                                                ReasonRef.newBuilder()
                                                                                        .setKey("semantic_match"))
                                                                        .build())
                                                        .setMetadata(
                                                                ResponseMetadata.newBuilder()
                                                                        .setGeneratedAt(
                                                                                Timestamp.newBuilder()
                                                                                        .setSeconds(1))
                                                                        .setRankingPolicyRef(
                                                                                PolicyRef.newBuilder()
                                                                                        .setKey("discover-v1")
                                                                                        .setVersionId("discover-v1"))
                                                                        .setFeatureSetRef(
                                                                                FeatureRef.newBuilder()
                                                                                        .setKey("v2")
                                                                                        .setVersionId("v2"))
                                                                        .build())
                                                        .build());
                                        responseObserver.onCompleted();
                                    }
                                })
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
                                                                        .setId("python")
                                                                        .setCanonicalName("Python")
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
                                                BatchGetTrendSummaryResponse.newBuilder().build());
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
                                                BatchGetGraphSummaryResponse.newBuilder().build());
                                        responseObserver.onCompleted();
                                    }
                                })
                        .build()
                        .start();

        channel = InProcessChannelBuilder.forName(serverName).directExecutor().build();
        when(internalGrpcClients.getRecommendationServiceStub())
                .thenReturn(RecommendationServiceGrpc.newBlockingStub(channel));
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
    void discoverTechnologiesQueryForwardsReasonRefsAsReasonCodes() {
        var executionResult =
                dgsQueryExecutor.execute(
                        """
            query {
              discoverTechnologies(input: { entityIds: ["docker"], surface: "discover", limit: 5 }) {
                items {
                  technology { id canonicalName }
                  reasonCodes
                  rank
                  score
                }
              }
            }
            """);

        assertThat(executionResult.getErrors()).isEmpty();

        @SuppressWarnings("unchecked")
        Map<String, Object> discovery =
                (Map<String, Object>)
                        ((Map<String, Object>) executionResult.getData())
                                .get("discoverTechnologies");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) discovery.get("items");
        assertThat(items).hasSize(1);

        @SuppressWarnings("unchecked")
        Map<String, Object> technology = (Map<String, Object>) items.get(0).get("technology");
        assertThat(technology.get("id")).isEqualTo("python");
        assertThat(technology.get("canonicalName")).isEqualTo("Python");
        assertThat(items.get(0).get("rank")).isEqualTo(1);
        assertThat(((Number) items.get(0).get("score")).doubleValue())
                .isCloseTo(0.91, org.assertj.core.data.Offset.offset(1e-6));
        assertThat((List<String>) items.get(0).get("reasonCodes"))
                .containsExactly("trending", "graph_neighbor", "semantic_match");
    }
}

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
class SearchTechnologiesGraphQlTest {
    @Autowired private DgsQueryExecutor dgsQueryExecutor;

    @MockBean private InternalGrpcClients internalGrpcClients;

    private ManagedChannel channel;
    private Server server;

    @BeforeEach
    void setUpCatalogStub() throws Exception {
        String serverName = InProcessServerBuilder.generateName();
        server =
                InProcessServerBuilder.forName(serverName)
                        .directExecutor()
                        .addService(
                                new CatalogServiceGrpc.CatalogServiceImplBase() {
                                    @Override
                                    public void searchEntities(
                                            SearchEntitiesRequest request,
                                            StreamObserver<SearchEntitiesResponse>
                                                    responseObserver) {
                                        Entity kubernetes =
                                                Entity.newBuilder()
                                                        .setId("kubernetes")
                                                        .setName("Kubernetes")
                                                        .setCanonicalName("Kubernetes")
                                                        .addAliases("k8s")
                                                        .setCategory("infrastructure")
                                                        .setMaturity("mature")
                                                        .setDescription(
                                                                "Open-source orchestration platform.")
                                                        .setQualityScore(0.95f)
                                                        .build();
                                        responseObserver.onNext(
                                                SearchEntitiesResponse.newBuilder()
                                                        .setTotalCount(1)
                                                        .addResults(
                                                                SearchHit.newBuilder()
                                                                        .setEntity(kubernetes)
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
    void searchTechnologiesQueryReturnsKubernetesThroughGateway() {
        var executionResult =
                dgsQueryExecutor.execute(
                        """
            query {
              searchTechnologies(query: "kubernetes") {
                totalCount
                items {
                  technology {
                    canonicalName
                    aliases
                    maturity
                  }
                }
              }
            }
            """);

        assertThat(executionResult.getErrors()).isEmpty();

        @SuppressWarnings("unchecked")
        Map<String, Object> searchTechnologies =
                (Map<String, Object>)
                        ((Map<String, Object>) executionResult.getData()).get("searchTechnologies");
        assertThat(searchTechnologies.get("totalCount")).isEqualTo(1);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items =
                (List<Map<String, Object>>) searchTechnologies.get("items");
        assertThat(items).hasSize(1);

        @SuppressWarnings("unchecked")
        Map<String, Object> technology =
                (Map<String, Object>) ((Map<String, Object>) items.get(0).get("technology"));
        assertThat(technology.get("canonicalName")).isEqualTo("Kubernetes");
        assertThat((List<String>) technology.get("aliases")).containsExactly("k8s");
        assertThat(technology.get("maturity")).isEqualTo("mature");
    }
}

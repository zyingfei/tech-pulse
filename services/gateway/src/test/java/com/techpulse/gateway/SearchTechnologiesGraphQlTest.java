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
                                        Entity docker =
                                                Entity.newBuilder()
                                                        .setId("docker")
                                                        .setName("Docker")
                                                        .setCanonicalName("Docker")
                                                        .addAliases("docker-engine")
                                                        .setCategory("infrastructure")
                                                        .setMaturity("mature")
                                                        .setDescription(
                                                                "Container runtime and packaging platform.")
                                                        .setQualityScore(0.65f)
                                                        .build();
                                        Entity dockerfile =
                                                Entity.newBuilder()
                                                        .setId("dockerfile")
                                                        .setName("Dockerfile")
                                                        .setCanonicalName("Dockerfile")
                                                        .setCategory("infrastructure")
                                                        .setMaturity("mature")
                                                        .setDescription("Docker build recipe format.")
                                                        .setQualityScore(0.95f)
                                                        .build();
                                        responseObserver.onNext(
                                                SearchEntitiesResponse.newBuilder()
                                                        .setTotalCount(2)
                                                        .addResults(
                                                                SearchHit.newBuilder()
                                                                        .setEntity(docker)
                                                                        .setLexicalScore(1.0f)
                                                                        .setSemanticScore(1.0f)
                                                                        .addMatchedAliases("docker-engine")
                                                                        .build())
                                                        .addResults(
                                                                SearchHit.newBuilder()
                                                                        .setEntity(dockerfile)
                                                                        .setLexicalScore(0.75f)
                                                                        .setSemanticScore(0.449f)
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
    void searchTechnologiesQueryPreservesRankedOrderAndScoresThroughGateway() {
        var executionResult =
                dgsQueryExecutor.execute(
                        """
            query {
              searchTechnologies(query: "docker") {
                totalCount
                items {
                  technology {
                    id
                    canonicalName
                    aliases
                    maturity
                  }
                  lexicalScore
                  semanticScore
                }
              }
            }
            """);

        assertThat(executionResult.getErrors()).isEmpty();

        @SuppressWarnings("unchecked")
        Map<String, Object> searchTechnologies =
                (Map<String, Object>)
                        ((Map<String, Object>) executionResult.getData()).get("searchTechnologies");
        assertThat(searchTechnologies.get("totalCount")).isEqualTo(2);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items =
                (List<Map<String, Object>>) searchTechnologies.get("items");
        assertThat(items).hasSize(2);

        @SuppressWarnings("unchecked")
        Map<String, Object> firstTechnology =
                (Map<String, Object>) ((Map<String, Object>) items.get(0).get("technology"));
        assertThat(firstTechnology.get("id")).isEqualTo("docker");
        assertThat(firstTechnology.get("canonicalName")).isEqualTo("Docker");
        assertThat((List<String>) firstTechnology.get("aliases")).containsExactly("docker-engine");
        assertThat(firstTechnology.get("maturity")).isEqualTo("mature");
        assertThat(((Number) items.get(0).get("lexicalScore")).doubleValue())
                .isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-6));
        assertThat(((Number) items.get(0).get("semanticScore")).doubleValue())
                .isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-6));

        @SuppressWarnings("unchecked")
        Map<String, Object> secondTechnology =
                (Map<String, Object>) ((Map<String, Object>) items.get(1).get("technology"));
        assertThat(secondTechnology.get("id")).isEqualTo("dockerfile");
        assertThat(secondTechnology.get("canonicalName")).isEqualTo("Dockerfile");
        assertThat(((Number) items.get(1).get("lexicalScore")).doubleValue())
                .isCloseTo(0.75, org.assertj.core.data.Offset.offset(1e-6));
        assertThat(((Number) items.get(1).get("semanticScore")).doubleValue())
                .isCloseTo(0.449, org.assertj.core.data.Offset.offset(1e-6));
    }
}

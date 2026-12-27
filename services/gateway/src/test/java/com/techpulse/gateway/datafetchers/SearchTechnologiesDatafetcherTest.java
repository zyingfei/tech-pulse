package com.techpulse.gateway.datafetchers;

import static org.assertj.core.api.Assertions.assertThat;

import com.techpulse.gateway.generated.types.TechnologyHit;
import com.techpulse.gateway.generated.types.TechnologySearchResult;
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

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class SearchTechnologiesDatafetcherTest {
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
    void mapsCatalogResponseFieldsIntoTechnologySearchResult() throws Exception {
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
                                                                "Open-source orchestration"
                                                                    + " platform.")
                                                        .setQualityScore(0.95f)
                                                        .build();
                                        responseObserver.onNext(
                                                SearchEntitiesResponse.newBuilder()
                                                        .setTotalCount(1)
                                                        .addResults(
                                                                SearchHit.newBuilder()
                                                                        .setEntity(kubernetes)
                                                                        .addMatchedAliases("k8s")
                                                                        .build())
                                                        .build());
                                        responseObserver.onCompleted();
                                    }
                                })
                        .build()
                        .start();

        channel = InProcessChannelBuilder.forName(serverName).directExecutor().build();
        SearchTechnologiesDatafetcher fetcher =
                new SearchTechnologiesDatafetcher(CatalogServiceGrpc.newBlockingStub(channel));

        TechnologySearchResult result = fetcher.searchTechnologies("kubernetes", 5, false);

        assertThat(result.getTotalCount()).isEqualTo(1);
        assertThat(result.getItems()).hasSize(1);
        TechnologyHit hit = result.getItems().get(0);
        assertThat(hit.getTechnology().getId()).isEqualTo("kubernetes");
        assertThat(hit.getTechnology().getCanonicalName()).isEqualTo("Kubernetes");
        assertThat(hit.getTechnology().getAliases()).containsExactly("k8s");
        assertThat(hit.getTechnology().getMaturity()).isEqualTo("mature");
        assertThat(hit.getMatchedAliases()).containsExactly("k8s");
    }
}

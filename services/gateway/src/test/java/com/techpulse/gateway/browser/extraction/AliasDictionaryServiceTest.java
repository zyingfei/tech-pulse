package com.techpulse.gateway.browser.extraction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.techpulse.gateway.browser.BrowserFacadeProperties;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.proto.catalog.AliasEnrichment;
import com.techpulse.proto.catalog.CatalogServiceGrpc;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.catalog.GetAliasEnrichmentRequest;
import com.techpulse.proto.catalog.GetAliasEnrichmentResponse;
import com.techpulse.proto.catalog.SearchEntitiesRequest;
import com.techpulse.proto.catalog.SearchEntitiesResponse;
import com.techpulse.proto.catalog.SearchHit;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import java.util.List;
import java.util.Set;
import org.ahocorasick.trie.Trie;
import org.junit.jupiter.api.Test;

class AliasDictionaryServiceTest {

    @Test
    void governedTriesExcludeTitleOnlyAliasesFromBody() throws Exception {
        Entity cloud = entity("aws_cloud_services", "AWS Cloud Services", "cloud");
        Entity quarkus = entity("quarkus", "Quarkus", "quarkus");
        try (GrpcFixture grpcFixture =
                new GrpcFixture(
                        List.of(cloud, quarkus),
                        List.of(
                                alias("aws_cloud_services", "cloud", "title_heading_only", true),
                                alias("quarkus", "quarkus", "body_allowed", true)))) {
            AliasDictionaryService service =
                    new AliasDictionaryService(grpcFixture.grpcClients(), properties(true));
            try {
                service.scheduledRefresh();

                assertThat(keywords(service.bodyTrie(), "cloud quarkus"))
                        .containsExactlyInAnyOrder("quarkus");
                assertThat(keywords(service.titleHeadingTrie(), "cloud quarkus"))
                        .containsExactlyInAnyOrder("cloud", "quarkus");
            } finally {
                service.shutdown();
            }
        }
    }

    @Test
    void enrichmentByEntityIdCollectsAllAliasRowsPerEntity() throws Exception {
        Entity entity = entity("react", "React", "react", "reactjs");
        try (GrpcFixture grpcFixture =
                new GrpcFixture(
                        List.of(entity),
                        List.of(
                                alias("react", "react", "body_allowed", true),
                                alias("react", "reactjs", "body_allowed", true)))) {
            AliasDictionaryService service =
                    new AliasDictionaryService(grpcFixture.grpcClients(), properties(true));
            try {
                service.scheduledRefresh();

                assertThat(service.aliasEnrichmentByEntityId().get("react"))
                        .hasSize(2)
                        .extracting(AliasEnrichment::getAliasText)
                        .containsExactlyInAnyOrder("react", "reactjs");
            } finally {
                service.shutdown();
            }
        }
    }

    @Test
    void canonicalNameHonorsTitleHeadingOnlyGovernance() throws Exception {
        // "Make" as a build-tool entity with its canonical name also marked
        // title_heading_only in the enrichment. Previously the canonical name
        // was routed through an unconditional path and landed in bodyTrie —
        // which is why real alpha probes on rust-lang.org surfaced Make 0.341
        // as a page entity.
        Entity make = entity("make", "Make");
        Entity react = entity("react", "React");
        try (GrpcFixture grpcFixture =
                new GrpcFixture(
                        List.of(make, react),
                        List.of(
                                alias("make", "make", "title_heading_only", true),
                                alias("react", "react", "body_allowed", true)))) {
            AliasDictionaryService service =
                    new AliasDictionaryService(grpcFixture.grpcClients(), properties(true));
            try {
                service.scheduledRefresh();

                assertThat(keywords(service.bodyTrie(), "make react"))
                        .containsExactlyInAnyOrder("react");
                assertThat(keywords(service.titleHeadingTrie(), "make react"))
                        .containsExactlyInAnyOrder("make", "react");
            } finally {
                service.shutdown();
            }
        }
    }

    @Test
    void canonicalNameDropsFromAllTriesWhenNotSurfaceable() throws Exception {
        // An entity whose only alias row is marked surfaceable=false should
        // not appear in either trie — not even the title/heading one.
        Entity junk = entity("with", "With");
        try (GrpcFixture grpcFixture =
                new GrpcFixture(
                        List.of(junk),
                        List.of(alias("with", "with", "body_allowed", false)))) {
            AliasDictionaryService service =
                    new AliasDictionaryService(grpcFixture.grpcClients(), properties(true));
            try {
                service.scheduledRefresh();

                assertThat(keywords(service.bodyTrie(), "with"))
                        .as("body trie must not contain non-surfaceable canonical name")
                        .doesNotContain("with");
                assertThat(keywords(service.titleHeadingTrie(), "with"))
                        .as("title/heading trie must not contain non-surfaceable canonical name")
                        .doesNotContain("with");
            } finally {
                service.shutdown();
            }
        }
    }

    @Test
    void canonicalNameWithoutEnrichmentStaysPermissive() throws Exception {
        // A newly-added catalog entity without any enrichment row should
        // still populate both tries — the fix must not silently demote
        // entities whose enrichment hasn't run yet. Long canonical (>=5
        // chars) is distinctive enough that the structural default falls
        // on the permissive side.
        Entity fresh = entity("langchain", "LangChain");
        try (GrpcFixture grpcFixture = new GrpcFixture(List.of(fresh), List.of())) {
            AliasDictionaryService service =
                    new AliasDictionaryService(grpcFixture.grpcClients(), properties(true));
            try {
                service.scheduledRefresh();

                assertThat(keywords(service.bodyTrie(), "langchain"))
                        .containsExactlyInAnyOrder("langchain");
                assertThat(keywords(service.titleHeadingTrie(), "langchain"))
                        .containsExactlyInAnyOrder("langchain");
            } finally {
                service.shutdown();
            }
        }
    }

    @Test
    void shortCanonicalWithoutEnrichmentDefaultsToTitleHeadingOnly() throws Exception {
        // The observed alpha regression: entity "Make" (build tool) is in the
        // catalog with canonical_name "Make" but has no matching alias row.
        // The enrichment pipeline therefore produces no governance row to
        // consult, and the gateway used to default canonical-name patterns
        // to body_allowed, letting "make" match in body text on every page.
        // The structural default now pushes length-<=4 canonicals into the
        // title/heading trie only — body scans ignore them until the catalog
        // provides a positive body_allowed signal (package/repo/url/acronym).
        Entity make = entity("make", "Make");
        Entity react = entity("react", "React"); // length 5, stays permissive
        try (GrpcFixture grpcFixture = new GrpcFixture(List.of(make, react), List.of())) {
            AliasDictionaryService service =
                    new AliasDictionaryService(grpcFixture.grpcClients(), properties(true));
            try {
                service.scheduledRefresh();

                assertThat(keywords(service.bodyTrie(), "make react"))
                        .as("short canonical 'make' must not match in body without a positive signal")
                        .containsExactlyInAnyOrder("react");
                assertThat(keywords(service.titleHeadingTrie(), "make react"))
                        .as("both canonicals stay in title/heading trie so ac_title still fires")
                        .containsExactlyInAnyOrder("make", "react");
            } finally {
                service.shutdown();
            }
        }
    }

    @Test
    void shortCanonicalWithBodyAllowedEnrichmentStaysPermissive() throws Exception {
        // When the enrichment pipeline HAS positively tagged a short
        // canonical as body_allowed (e.g. it has a package or repo proof),
        // the structural default must step aside. This is the regression
        // guard for legit short tech: "Vue" / "Go" / "npm" / "Rx" etc.
        Entity vue = entity("vue", "Vue");
        try (GrpcFixture grpcFixture =
                new GrpcFixture(
                        List.of(vue),
                        List.of(alias("vue", "vue", "body_allowed", true)))) {
            AliasDictionaryService service =
                    new AliasDictionaryService(grpcFixture.grpcClients(), properties(true));
            try {
                service.scheduledRefresh();

                assertThat(keywords(service.bodyTrie(), "vue"))
                        .as("positive body_allowed enrichment beats the structural length default")
                        .containsExactlyInAnyOrder("vue");
            } finally {
                service.shutdown();
            }
        }
    }

    @Test
    void disabledGovernanceFallsBackToSinglePermissiveTrie() throws Exception {
        Entity cloud = entity("aws_cloud_services", "AWS Cloud Services", "cloud");
        try (GrpcFixture grpcFixture =
                new GrpcFixture(
                        List.of(cloud),
                        List.of(
                                alias(
                                        "aws_cloud_services",
                                        "cloud",
                                        "title_heading_only",
                                        true)))) {
            AliasDictionaryService service =
                    new AliasDictionaryService(grpcFixture.grpcClients(), properties(false));
            try {
                service.scheduledRefresh();

                assertThat(keywords(service.bodyTrie(), "cloud"))
                        .containsExactlyInAnyOrder("cloud");
                assertThat(keywords(service.titleHeadingTrie(), "cloud"))
                        .containsExactlyInAnyOrder("cloud");
            } finally {
                service.shutdown();
            }
        }
    }

    private static BrowserFacadeProperties properties(boolean aliasGovernanceEnabled) {
        return new BrowserFacadeProperties(
                40_000,
                5_000,
                50,
                100,
                100,
                6,
                8,
                6,
                4,
                5,
                60,
                4_000,
                "meili_ac",
                "http://meilisearch:7700",
                "",
                "technologies",
                500,
                10,
                3600,
                3,
                aliasGovernanceEnabled,
                false,
                "",
                "",
                false,
                1.5d);
    }

    private static Entity entity(String id, String canonicalName, String... aliases) {
        return Entity.newBuilder()
                .setId(id)
                .setCanonicalName(canonicalName)
                .addAllAliases(List.of(aliases))
                .build();
    }

    private static AliasEnrichment alias(
            String entityId, String aliasText, String matchPolicy, boolean surfaceable) {
        return AliasEnrichment.newBuilder()
                .setEntityId(entityId)
                .setAliasText(aliasText)
                .setMatchPolicy(matchPolicy)
                .setAliasKind("unknown")
                .setSurfaceable(surfaceable)
                .setAmbiguityScore(0.0f)
                .build();
    }

    private static Set<String> keywords(Trie trie, String text) {
        return trie.parseText(text).stream().map(emit -> emit.getKeyword()).collect(java.util.stream.Collectors.toSet());
    }

    private static final class GrpcFixture implements AutoCloseable {
        private final ManagedChannel channel;
        private final InternalGrpcClients grpcClients;
        private final Server server;

        private GrpcFixture(List<Entity> entities, List<AliasEnrichment> aliases) throws Exception {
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
                                            SearchEntitiesResponse.Builder response =
                                                    SearchEntitiesResponse.newBuilder();
                                            for (Entity entity : entities) {
                                                response.addResults(
                                                        SearchHit.newBuilder()
                                                                .setEntity(entity)
                                                                .build());
                                            }
                                            responseObserver.onNext(
                                                    response
                                                            .setTotalCount(response.getResultsCount())
                                                            .build());
                                            responseObserver.onCompleted();
                                        }

                                        @Override
                                        public void getAliasEnrichment(
                                                GetAliasEnrichmentRequest request,
                                                StreamObserver<GetAliasEnrichmentResponse>
                                                        responseObserver) {
                                            responseObserver.onNext(
                                                    GetAliasEnrichmentResponse.newBuilder()
                                                            .addAllAliases(aliases)
                                                            .build());
                                            responseObserver.onCompleted();
                                        }
                                    })
                            .build()
                            .start();

            channel = InProcessChannelBuilder.forName(serverName).directExecutor().build();
            grpcClients = mock(InternalGrpcClients.class);
            when(grpcClients.getCatalogServiceStub())
                    .thenReturn(CatalogServiceGrpc.newBlockingStub(channel));
        }

        private InternalGrpcClients grpcClients() {
            return grpcClients;
        }

        @Override
        public void close() {
            channel.shutdownNow();
            server.shutdownNow();
        }
    }
}

package com.techpulse.recommendation.grpc;

import static org.assertj.core.api.Assertions.assertThat;

import com.techpulse.proto.common.RequestContext;
import com.techpulse.proto.recommendation.DiscoverTechnologiesRequest;
import com.techpulse.proto.recommendation.DiscoverTechnologiesResponse;
import com.techpulse.proto.recommendation.Recommendation;
import com.techpulse.recommendation.candidate.CandidateContext;
import com.techpulse.recommendation.candidate.CandidateProvider;
import com.techpulse.recommendation.ranking.RankingOrchestrator;
import com.techpulse.recommendation.ranking.RankingOrchestrator.RankOptions;
import com.techpulse.recommendation.ranking.RankingOrchestrator.RankResult;
import io.grpc.stub.StreamObserver;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class RecommendationServiceImplTest {

    @Test
    void seededDiscoverCarriesProviderReasonKeysIntoRankOptions() {
        CandidateProvider graphNeighbor =
                new CandidateProvider() {
                    @Override
                    public String name() {
                        return "graph_neighbor";
                    }

                    @Override
                    public List<String> generateCandidates(CandidateContext context) {
                        return List.of("python", "redis");
                    }
                };
        CandidateProvider semantic =
                new CandidateProvider() {
                    @Override
                    public String name() {
                        return "semantic";
                    }

                    @Override
                    public List<String> generateCandidates(CandidateContext context) {
                        return List.of("redis", "postgresql");
                    }
                };

        CapturingRanker ranker =
                new CapturingRanker(
                        new RankResult(
                                List.of(
                                        Recommendation.newBuilder()
                                                .setEntityId("redis")
                                                .setRank(1)
                                                .build()),
                                "discover-v1",
                                "v2",
                                "baseline-linear"));

        RecommendationServiceImpl service =
                new RecommendationServiceImpl(List.of(graphNeighbor, semantic), ranker);
        RecordingObserver<DiscoverTechnologiesResponse> observer = new RecordingObserver<>();

        service.discoverTechnologies(
                DiscoverTechnologiesRequest.newBuilder()
                        .addSeedEntityIds("docker")
                        .setLimit(5)
                        .setSurface("discover")
                        .setContext(RequestContext.getDefaultInstance())
                        .build(),
                observer);

        assertThat(ranker.lastEntityIds).containsExactly("python", "redis", "postgresql");
        assertThat(ranker.lastLimit).isEqualTo(5);

        Map<String, Set<String>> candidateReasonKeys = ranker.lastOptions.candidateReasonKeys();
        assertThat(candidateReasonKeys.get("python")).containsExactly("graph_neighbor");
        assertThat(candidateReasonKeys.get("redis"))
                .containsExactlyInAnyOrder("graph_neighbor", "semantic_match");
        assertThat(candidateReasonKeys.get("postgresql")).containsExactly("semantic_match");
        assertThat(observer.value.get()).isNotNull();
        assertThat(observer.value.get().getRecommendationsCount()).isEqualTo(1);
    }

    @Test
    void browserSidepanelDiscover_populatesActiveModelVersion() {
        CandidateProvider graphNeighbor =
                new CandidateProvider() {
                    @Override
                    public String name() {
                        return "graph_neighbor";
                    }

                    @Override
                    public List<String> generateCandidates(CandidateContext context) {
                        return List.of("redis");
                    }
                };

        CapturingRanker ranker =
                new CapturingRanker(
                        new RankResult(
                                List.of(
                                        Recommendation.newBuilder()
                                                .setEntityId("redis")
                                                .setRank(1)
                                                .build()),
                                "discover-v1",
                                "v2",
                                "baseline-linear-browser-v1",
                                "baseline-linear-browser-v1"));

        RecommendationServiceImpl service =
                new RecommendationServiceImpl(List.of(graphNeighbor), ranker);
        RecordingObserver<DiscoverTechnologiesResponse> observer = new RecordingObserver<>();

        service.discoverTechnologies(
                DiscoverTechnologiesRequest.newBuilder()
                        .addSeedEntityIds("docker")
                        .setSurface("browser_sidepanel")
                        .setContext(RequestContext.newBuilder().setRequestId("req-123").build())
                        .build(),
                observer);

        assertThat(ranker.lastOptions.requestId()).isEqualTo("req-123");
        assertThat(observer.value.get()).isNotNull();
        assertThat(observer.value.get().getActiveModelVersion())
                .isEqualTo("baseline-linear-browser-v1");
    }

    private static final class CapturingRanker extends RankingOrchestrator {
        private final RankResult result;
        private List<String> lastEntityIds = List.of();
        private int lastLimit;
        private RankOptions lastOptions;

        private CapturingRanker(RankResult result) {
            super(null, null, null);
            this.result = result;
        }

        @Override
        public RankResult rank(List<String> entityIds, int limit, RankOptions opts) {
            this.lastEntityIds = List.copyOf(entityIds);
            this.lastLimit = limit;
            this.lastOptions = opts;
            return result;
        }
    }

    private static final class RecordingObserver<T> implements StreamObserver<T> {
        private final AtomicReference<T> value = new AtomicReference<>();

        @Override
        public void onNext(T value) {
            this.value.set(value);
        }

        @Override
        public void onError(Throwable t) {
            throw new AssertionError(t);
        }

        @Override
        public void onCompleted() {}
    }
}

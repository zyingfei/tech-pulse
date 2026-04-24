package com.techpulse.gateway.browser;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.techpulse.gateway.browser.BrowserFacadeProperties.CorroborationProperties;
import com.techpulse.gateway.browser.BrowserFacadeProperties.DenseRetrievalProperties;
import com.techpulse.gateway.browser.BrowserFacadeProperties.TopicFitProperties;
import com.techpulse.gateway.browser.extraction.EntityExtractionStrategy.SignalSource;
import com.techpulse.gateway.config.RequestContextFactory;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import com.techpulse.proto.catalog.Entity;
import com.techpulse.proto.common.RequestContext;
import io.micrometer.observation.ObservationRegistry;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Pure-function tests for the corroboration penalty.
 *
 * <p>Note: the "penalty runs before pageEntityLimit truncation" ordering is covered end-to-end by
 * {@link BrowserFacadeServiceTest} (which uses real in-process gRPC fixtures) — we don't duplicate
 * that here because final gRPC stub classes can't be Mockito-mocked.
 */
class CorroborationPenaltyTest {

    @Test
    void bodyOnlyMultiMentionCorroborationScoresAboveSingleMention() {
        BrowserFacadeService service = service();
        Entity entity = entity("body", "Body", 0.7f);

        double singleMention =
                service.applyCorroborationPenalty(
                        0.9d,
                        List.of(SignalSource.withMentions("ac_body", 0.5d, 1, 1)),
                        entity,
                        defaultCorroboration(true));
        double corroborated =
                service.applyCorroborationPenalty(
                        0.9d,
                        List.of(SignalSource.withMentions("ac_body", 0.5d, 3, 2)),
                        entity,
                        defaultCorroboration(true));

        assertThat(corroborated / 0.9d).isGreaterThanOrEqualTo(0.3d);
        assertThat(corroborated).isGreaterThan(singleMention);
    }

    @Test
    void headingMentionPromotesWithoutBodySignal() {
        BrowserFacadeService service = service();

        double penalized =
                service.applyCorroborationPenalty(
                        0.9d,
                        List.of(SignalSource.of("meili_heading", 1.0d)),
                        entity("anchor", "Anchor", 0.7f),
                        defaultCorroboration(true));

        assertThat(penalized / 0.9d).isGreaterThanOrEqualTo(0.45d);
    }

    @Test
    void qualityScoreFloorPreventsZeroScore() {
        BrowserFacadeService service = service();

        double penalized =
                service.applyCorroborationPenalty(
                        0.9d,
                        List.of(SignalSource.of("meili_title", 1.0d)),
                        entity("zero-quality", "Zero Quality", 0.0f),
                        defaultCorroboration(true));

        assertThat(penalized).isGreaterThan(0.0d);
    }

    @Test
    void disabledCorroborationReturnsInputScore() {
        BrowserFacadeService service = service();

        double penalized =
                service.applyCorroborationPenalty(
                        0.9d,
                        List.of(SignalSource.withMentions("ac_body", 0.5d, 1, 1)),
                        entity("body", "Body", 0.5f),
                        defaultCorroboration(false));

        assertThat(penalized).isEqualTo(0.9d);
    }

    private static BrowserFacadeService service() {
        return new BrowserFacadeService(
                mock(InternalGrpcClients.class),
                requestContextFactory(),
                properties("custom", 6),
                defaultCorroboration(true),
                new TopicFitProperties(true, 0.5d, 0.35d, 150, 4000, 0.7d),
                new DenseRetrievalProperties(false, 0.35d, 25, 250, 4000),
                mock(TopicFitService.class),
                new ObjectMapper(),
                Map.of(),
                ObservationRegistry.NOOP);
    }

    private static BrowserFacadeProperties properties(String strategy, int pageEntityLimit) {
        return new BrowserFacadeProperties(
                40_000,
                5_000,
                50,
                100,
                100,
                pageEntityLimit,
                8,
                6,
                4,
                5,
                60,
                4_000,
                strategy,
                "http://meilisearch:7700",
                "",
                "technologies",
                500,
                10,
                3600,
                3,
                true,
                false,
                "",
                "",
                false,
                1.5d,
                false);
    }

    private static CorroborationProperties defaultCorroboration(boolean enabled) {
        return new CorroborationProperties(
                1.0d,
                0.2d,
                0.25d,
                1,
                Set.of(
                        "meili_title",
                        "ac_title",
                        "meili_heading",
                        "ac_heading",
                        "meili_selection",
                        "ac_selection"),
                Set.of("meili_body", "ac_body", "token_frequency_alias", "gliner_span"),
                enabled);
    }

    private static Entity entity(String id, String canonicalName, float qualityScore) {
        return Entity.newBuilder()
                .setId(id)
                .setCanonicalName(canonicalName)
                .setQualityScore(qualityScore)
                .build();
    }

    private static RequestContextFactory requestContextFactory() {
        RequestContextFactory factory = mock(RequestContextFactory.class);
        when(factory.create())
                .thenReturn(RequestContext.newBuilder().setRequestId("req-1").build());
        return factory;
    }
}

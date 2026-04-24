package com.techpulse.gateway.browser.extraction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.techpulse.gateway.browser.BrowserFacadeProperties.NerSidecarProperties;
import java.net.http.HttpTimeoutException;
import java.util.List;
import java.util.concurrent.TimeUnit;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.Test;

class NerSidecarClientTest {

    @Test
    void findSpansSendsExpectedRequestAndParsesResponse() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(
                    new MockResponse()
                            .setResponseCode(200)
                            .setHeader("Content-Type", "application/json")
                            .setBody(
                                    """
                                    {
                                      "spans": [
                                        {
                                          "text": "Kubernetes",
                                          "label": "container technology",
                                          "score": 0.88,
                                          "char_start": 0,
                                          "char_end": 10,
                                          "chunk_idx": 0
                                        }
                                      ],
                                      "stats": {
                                        "chunks_processed": 1,
                                        "model_name": "urchade/gliner_small-v2.1",
                                        "phrase_matcher_hits": 0,
                                        "inference_ms": 7,
                                        "degraded": false
                                      }
                                    }
                                    """));
            server.start();

            HttpNerSidecarClient client =
                    new HttpNerSidecarClient(
                            new NerSidecarProperties(
                                    false,
                                    server.url("/").toString(),
                                    500,
                                    4000,
                                    0.3d,
                                    List.of("software tool", "container technology")),
                            new ObjectMapper());

            NerSidecarClient.SpanResponse response =
                    client.findSpans("Kubernetes is great", List.of("container technology"));

            JsonNode requestBody =
                    new ObjectMapper().readTree(server.takeRequest(1, TimeUnit.SECONDS).getBody().readUtf8());
            assertThat(requestBody.get("text").asText()).isEqualTo("Kubernetes is great");
            assertThat(requestBody.get("labels")).hasSize(1);
            assertThat(requestBody.get("threshold").asDouble()).isEqualTo(0.3d);
            assertThat(requestBody.get("chunk_chars").asInt()).isEqualTo(1500);
            assertThat(requestBody.get("chunk_overlap").asInt()).isEqualTo(200);
            assertThat(requestBody.get("max_chunks").asInt()).isEqualTo(40);

            assertThat(response.degraded()).isFalse();
            assertThat(response.spans()).hasSize(1);
            assertThat(response.spans().getFirst().text()).isEqualTo("Kubernetes");
        }
    }

    @Test
    void findSpansPropagatesTimeouts() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(
                    new MockResponse()
                            .setResponseCode(200)
                            .setHeadersDelay(2_000, TimeUnit.MILLISECONDS)
                            .setBodyDelay(2_000, TimeUnit.MILLISECONDS)
                            .setBody("{\"spans\":[],\"stats\":{\"degraded\":false}}"));
            server.start();

            HttpNerSidecarClient client =
                    new HttpNerSidecarClient(
                            new NerSidecarProperties(
                                    false, server.url("/").toString(), 50, 4000, 0.3d, List.of()),
                            new ObjectMapper());

            assertThatThrownBy(() -> client.findSpans("timeout", List.of("software tool")))
                    .hasCauseInstanceOf(HttpTimeoutException.class);
        }
    }
}

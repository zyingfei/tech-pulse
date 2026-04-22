package com.techpulse.gateway.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.techpulse.gateway.Application;
import com.techpulse.gateway.grpc.InternalGrpcClients;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

@SpringBootTest(
    classes = Application.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "grpc.server.port=0",
      "techpulse.frontend.allowed-origin-patterns=http://localhost:*,http://127.0.0.1:*,http://test-env.example:*",
      "techpulse.browser.allowed-origin-patterns=chrome-extension://*"
    })
class ServletCorsConfigurationTest {

  @LocalServerPort private int port;

  @Autowired private TestRestTemplate restTemplate;

  @MockBean private InternalGrpcClients internalGrpcClients;

  @Test
  void graphqlPreflightAllowsLocalFrontendOrigin() {
    HttpHeaders headers = new HttpHeaders();
    headers.setOrigin("http://localhost:5173");
    headers.add(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST");

    ResponseEntity<String> response =
        restTemplate.exchange(
            URI.create("http://localhost:" + port + "/graphql"),
            HttpMethod.OPTIONS,
            new HttpEntity<>(headers),
            String.class);

    assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
    assertThat(response.getHeaders().getAccessControlAllowOrigin())
        .isEqualTo("http://localhost:5173");
    assertThat(response.getHeaders().getAccessControlAllowCredentials()).isTrue();
    assertThat(response.getHeaders().getFirst(HttpHeaders.VARY)).contains("Origin");
  }

  @Test
  void graphqlPreflightAllowsConfiguredTestEnvOrigin() {
    HttpHeaders headers = new HttpHeaders();
    headers.setOrigin("http://test-env.example:4173");
    headers.add(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST");

    ResponseEntity<String> response =
        restTemplate.exchange(
            URI.create("http://localhost:" + port + "/graphql"),
            HttpMethod.OPTIONS,
            new HttpEntity<>(headers),
            String.class);

    assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
    assertThat(response.getHeaders().getAccessControlAllowOrigin())
        .isEqualTo("http://test-env.example:4173");
    assertThat(response.getHeaders().getAccessControlAllowCredentials()).isTrue();
    assertThat(response.getHeaders().getFirst(HttpHeaders.VARY)).contains("Origin");
  }

  @Test
  void browserFacadePreflightAllowsChromeExtensionOrigin() {
    HttpHeaders headers = new HttpHeaders();
    headers.setOrigin("chrome-extension://abcdefghijklmnop");
    headers.add(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET");

    ResponseEntity<String> response =
        restTemplate.exchange(
            URI.create("http://localhost:" + port + "/api/browser/config"),
            HttpMethod.OPTIONS,
            new HttpEntity<>(headers),
            String.class);

    assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
    assertThat(response.getHeaders().getAccessControlAllowOrigin())
        .isEqualTo("chrome-extension://abcdefghijklmnop");
    assertThat(Boolean.TRUE.equals(response.getHeaders().getAccessControlAllowCredentials()))
        .isFalse();
  }
}

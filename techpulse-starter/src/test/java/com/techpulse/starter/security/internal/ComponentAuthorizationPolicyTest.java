package com.techpulse.starter.security.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ComponentAuthorizationPolicyTest {

  @Test
  void matrix_allows_listed_edges_and_denies_unlisted_edges() {
    ComponentAuthorizationPolicy policy = policy();

    assertThat(policy.isAllowed("gateway", "recommendation", "recommendation:read")).isTrue();
    assertThat(policy.isAllowed("insight", "recommendation", "recommendation:read")).isTrue();
    assertThat(policy.isAllowed("gateway", "entity-catalog", "entity:read")).isTrue();
    assertThat(policy.isAllowed("insight", "entity-catalog", "entity:read")).isTrue();
    assertThat(policy.isAllowed("recommendation", "entity-catalog", "entity:read")).isTrue();
    assertThat(policy.isAllowed("gateway", "graph-adjacency", "graph:read")).isTrue();
    assertThat(policy.isAllowed("insight", "graph-adjacency", "graph:read")).isTrue();
    assertThat(policy.isAllowed("gateway", "trend-signal", "trend:read")).isTrue();
    assertThat(policy.isAllowed("insight", "trend-signal", "trend:read")).isTrue();
    assertThat(policy.isAllowed("gateway", "streaming-signal", "event:write")).isTrue();
    assertThat(policy.isAllowed("gateway", "insight", "insight:read")).isTrue();
    assertThat(policy.isAllowed("admin-service", "admin-service", "admin:write")).isTrue();

    assertThat(policy.isAllowed("recommendation", "gateway", "recommendation:read")).isFalse();
    assertThat(policy.isAllowed("gateway", "recommendation", "entity:read")).isFalse();
    assertThat(policy.isAllowed("unknown", "recommendation", "recommendation:read")).isFalse();
    assertThat(policy.isAllowed("gateway", "missing-service", "recommendation:read")).isFalse();
    assertThat(policy.isAllowed("gateway", "recommendation", null)).isFalse();
  }

  static ComponentAuthorizationPolicy policy() {
    ComponentAuthorizationPolicy policy = new ComponentAuthorizationPolicy();
    policy.setMatrix(
        Map.of(
            "recommendation",
                component(
                    Map.of(
                        "gateway", Set.of("recommendation:read"),
                        "insight", Set.of("recommendation:read"))),
            "entity-catalog",
                component(
                    Map.of(
                        "gateway", Set.of("entity:read"),
                        "insight", Set.of("entity:read"),
                        "recommendation", Set.of("entity:read"))),
            "graph-adjacency",
                component(
                    Map.of(
                        "gateway", Set.of("graph:read"),
                        "insight", Set.of("graph:read"))),
            "trend-signal",
                component(
                    Map.of(
                        "gateway", Set.of("trend:read"),
                        "insight", Set.of("trend:read"))),
            "streaming-signal", component(Map.of("gateway", Set.of("event:write"))),
            "insight", component(Map.of("gateway", Set.of("insight:read"))),
            "admin-service", component(Map.of("admin-service", Set.of("admin:write")))));
    policy.afterPropertiesSet();
    return policy;
  }

  private static ComponentAuthorizationPolicy.ComponentPolicy component(
      Map<String, Set<String>> allowedCallers) {
    ComponentAuthorizationPolicy.ComponentPolicy component =
        new ComponentAuthorizationPolicy.ComponentPolicy();
    component.setAllowedCallers(allowedCallers);
    return component;
  }
}

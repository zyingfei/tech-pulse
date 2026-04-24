package com.techpulse.starter.security.internal;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("techpulse.security.authorization")
public class ComponentAuthorizationPolicy implements InitializingBean {

  private Map<String, ComponentPolicy> matrix = new LinkedHashMap<>();
  private Map<String, Map<String, Set<String>>> allowedByCaller = Map.of();

  public Map<String, ComponentPolicy> getMatrix() {
    return matrix;
  }

  public void setMatrix(Map<String, ComponentPolicy> matrix) {
    this.matrix = matrix == null ? new LinkedHashMap<>() : new LinkedHashMap<>(matrix);
  }

  @Override
  public void afterPropertiesSet() {
    Map<String, Map<String, Set<String>>> byCaller = new LinkedHashMap<>();
    matrix.forEach(
        (callee, policy) -> {
          if (policy == null || policy.getAllowedCallers() == null) {
            return;
          }
          policy
              .getAllowedCallers()
              .forEach(
                  (caller, scopes) ->
                      byCaller
                          .computeIfAbsent(caller, ignored -> new LinkedHashMap<>())
                          .put(callee, new LinkedHashSet<>(scopes)));
        });
    allowedByCaller = byCaller;
  }

  public boolean isAllowed(String caller, String callee, String requiredScope) {
    if (isBlank(caller) || isBlank(callee) || isBlank(requiredScope)) {
      return false;
    }
    return allowedByCaller
        .getOrDefault(caller, Map.of())
        .getOrDefault(callee, Set.of())
        .contains(requiredScope);
  }

  private static boolean isBlank(String value) {
    return value == null || value.isBlank();
  }

  public static class ComponentPolicy {
    private Map<String, Set<String>> allowedCallers = new LinkedHashMap<>();

    public Map<String, Set<String>> getAllowedCallers() {
      return allowedCallers;
    }

    public void setAllowedCallers(Map<String, Set<String>> allowedCallers) {
      this.allowedCallers =
          allowedCallers == null ? new LinkedHashMap<>() : new LinkedHashMap<>(allowedCallers);
    }
  }
}

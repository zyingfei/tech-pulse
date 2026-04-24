package com.techpulse.starter.security.internal;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

public class InternalServiceJwtAuthenticationConverter
    implements Converter<Jwt, AbstractAuthenticationToken> {

  private final String audiencePrefix;

  public InternalServiceJwtAuthenticationConverter() {
    this("svc:");
  }

  public InternalServiceJwtAuthenticationConverter(String audiencePrefix) {
    this.audiencePrefix = audiencePrefix;
  }

  @Override
  public AbstractAuthenticationToken convert(Jwt jwt) {
    List<String> scopes = scopes(jwt.getClaims().get("scope"));
    List<GrantedAuthority> authorities = new ArrayList<>();
    authorities.add(new SimpleGrantedAuthority("ROLE_INTERNAL_SERVICE"));
    scopes.stream()
        .map(scope -> new SimpleGrantedAuthority("SCOPE_" + scope))
        .forEach(authorities::add);

    String caller = stripPrefix(jwt.getSubject());
    String audience = jwt.getAudience().isEmpty() ? null : jwt.getAudience().get(0);
    InternalServicePrincipal principal =
        new InternalServicePrincipal(
            caller,
            audience,
            scopes,
            actor(jwt.getClaims().get("act")),
            jwt.getClaimAsString("request_id"));

    JwtAuthenticationToken token = new JwtAuthenticationToken(jwt, authorities, caller);
    token.setDetails(principal);
    return token;
  }

  private String stripPrefix(String value) {
    if (value != null && value.startsWith(audiencePrefix)) {
      return value.substring(audiencePrefix.length());
    }
    return value;
  }

  private static List<String> scopes(Object claim) {
    if (claim instanceof Collection<?> collection) {
      return collection.stream().filter(String.class::isInstance).map(String.class::cast).toList();
    }
    if (claim instanceof String scopeString && !scopeString.isBlank()) {
      return List.of(scopeString.split(" "));
    }
    return List.of();
  }

  private static InternalServicePrincipal.ActorInfo actor(Object claim) {
    if (!(claim instanceof Map<?, ?> map)) {
      return null;
    }
    return new InternalServicePrincipal.ActorInfo(
        stringValue(map.get("type")), stringValue(map.get("sub")), stringValue(map.get("email")));
  }

  private static String stringValue(Object value) {
    if (!(value instanceof String string) || string.isBlank()) {
      return null;
    }
    return string;
  }
}

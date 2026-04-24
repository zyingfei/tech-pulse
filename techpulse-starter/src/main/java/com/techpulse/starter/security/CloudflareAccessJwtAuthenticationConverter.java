package com.techpulse.starter.security;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * Maps a validated Cloudflare Access {@link Jwt} into a Spring Security {@link
 * AbstractAuthenticationToken} carrying a {@link TechPulsePrincipal}.
 *
 * <p>Claim mapping:
 *
 * <ul>
 *   <li>{@code email} → principal.email (and authority {@code ROLE_USER})
 *   <li>{@code sub} → principal.subject
 *   <li>{@code type == "service_token"} → principal.serviceToken + authority {@code
 *       ROLE_SERVICE_TOKEN}
 *   <li>{@code groups[]} → authority {@code ROLE_<GROUP>}
 *   <li>{@code iat} / {@code exp} → principal timestamps
 * </ul>
 *
 * <p>The {@code name} on the resulting {@link JwtAuthenticationToken} is the email for users and
 * the subject for service tokens — safe for logs and observability spans.
 */
public final class CloudflareAccessJwtAuthenticationConverter
        implements Converter<Jwt, AbstractAuthenticationToken> {

    private static final String CLAIM_EMAIL = "email";
    private static final String CLAIM_TYPE = "type";
    private static final String CLAIM_GROUPS = "groups";
    private static final String SERVICE_TOKEN_TYPE = "service_token";

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        String email = jwt.getClaimAsString(CLAIM_EMAIL);
        String subject = jwt.getSubject();
        String type = jwt.getClaimAsString(CLAIM_TYPE);
        boolean serviceToken = SERVICE_TOKEN_TYPE.equalsIgnoreCase(type);
        List<String> groups = jwt.getClaimAsStringList(CLAIM_GROUPS);

        List<GrantedAuthority> authorities = new ArrayList<>();
        authorities.add(
                new SimpleGrantedAuthority(serviceToken ? "ROLE_SERVICE_TOKEN" : "ROLE_USER"));
        if (groups != null) {
            for (String group : groups) {
                if (group == null || group.isBlank()) {
                    continue;
                }
                authorities.add(
                        new SimpleGrantedAuthority(
                                "ROLE_" + group.trim().toUpperCase(Locale.ROOT).replace(' ', '_')));
            }
        }

        TechPulsePrincipal principal =
                new TechPulsePrincipal(
                        email,
                        subject,
                        serviceToken,
                        jwt.getIssuedAt(),
                        jwt.getExpiresAt(),
                        groups == null ? List.of() : groups);

        String name = serviceToken || email == null || email.isBlank() ? subject : email;
        JwtAuthenticationToken token = new JwtAuthenticationToken(jwt, authorities, name);
        token.setDetails(principal);
        return token;
    }
}

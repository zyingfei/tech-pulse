package com.techpulse.gateway.rest;

import static org.assertj.core.api.Assertions.assertThat;

import com.techpulse.starter.security.TechPulsePrincipal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

class WhoamiControllerTest {

    private final WhoamiController controller = new WhoamiController();

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void anonymous_request_returns_false() {
        SecurityContextHolder.clearContext();

        WhoamiController.WhoamiResponse response = controller.whoami();

        assertThat(response.authenticated()).isFalse();
        assertThat(response.provider()).isEqualTo("none");
        assertThat(response.email()).isNull();
        assertThat(response.subject()).isNull();
    }

    @Test
    void anonymous_token_returns_false() {
        SecurityContext ctx = new SecurityContextImpl();
        ctx.setAuthentication(
                new AnonymousAuthenticationToken(
                        "anonymous",
                        "anonymousUser",
                        AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));
        SecurityContextHolder.setContext(ctx);

        WhoamiController.WhoamiResponse response = controller.whoami();

        assertThat(response.authenticated()).isFalse();
    }

    @Test
    void authenticated_cloudflare_access_user_returns_principal_details() {
        Instant now = Instant.parse("2026-04-23T10:00:00Z");
        Instant exp = now.plusSeconds(600);
        TechPulsePrincipal principal =
                new TechPulsePrincipal(
                        "alice@example.com", "cf-sub-1", false, now, exp, List.of("alpha-testers"));
        Jwt jwt =
                Jwt.withTokenValue("tok")
                        .header("alg", "RS256")
                        .subject("cf-sub-1")
                        .claim("email", "alice@example.com")
                        .issuedAt(now)
                        .expiresAt(exp)
                        .build();
        JwtAuthenticationToken token =
                new JwtAuthenticationToken(
                        jwt, AuthorityUtils.createAuthorityList("ROLE_USER"), "alice@example.com");
        token.setDetails(principal);
        SecurityContext ctx = new SecurityContextImpl();
        ctx.setAuthentication(token);
        SecurityContextHolder.setContext(ctx);

        WhoamiController.WhoamiResponse response = controller.whoami();

        assertThat(response.authenticated()).isTrue();
        assertThat(response.provider()).isEqualTo("cloudflare-access");
        assertThat(response.email()).isEqualTo("alice@example.com");
        assertThat(response.subject()).isEqualTo("cf-sub-1");
        assertThat(response.serviceToken()).isFalse();
        assertThat(response.groups()).containsExactly("alpha-testers");
        assertThat(response.issuedAt()).isEqualTo(now);
        assertThat(response.expiresAt()).isEqualTo(exp);
    }

    @Test
    void service_token_request_reports_service_token_flag() {
        TechPulsePrincipal principal =
                new TechPulsePrincipal(
                        null,
                        "ci-bot-1",
                        true,
                        Instant.now(),
                        Instant.now().plusSeconds(60),
                        List.of());
        Jwt jwt =
                Jwt.withTokenValue("tok")
                        .header("alg", "RS256")
                        .subject("ci-bot-1")
                        .claim("type", "service_token")
                        .issuedAt(Instant.now())
                        .expiresAt(Instant.now().plusSeconds(60))
                        .build();
        JwtAuthenticationToken token =
                new JwtAuthenticationToken(
                        jwt, AuthorityUtils.createAuthorityList("ROLE_SERVICE_TOKEN"), "ci-bot-1");
        token.setDetails(principal);
        SecurityContext ctx = new SecurityContextImpl();
        ctx.setAuthentication(token);
        SecurityContextHolder.setContext(ctx);

        WhoamiController.WhoamiResponse response = controller.whoami();

        assertThat(response.authenticated()).isTrue();
        assertThat(response.serviceToken()).isTrue();
        assertThat(response.subject()).isEqualTo("ci-bot-1");
        assertThat(response.email()).isNull();
    }
}

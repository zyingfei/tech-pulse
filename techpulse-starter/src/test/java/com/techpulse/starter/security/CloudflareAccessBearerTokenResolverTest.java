package com.techpulse.starter.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;

class CloudflareAccessBearerTokenResolverTest {

    private final CloudflareAccessBearerTokenResolver resolver =
            new CloudflareAccessBearerTokenResolver();

    @Test
    void header_takes_precedence_over_cookie() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getHeader("Cf-Access-Jwt-Assertion")).thenReturn("header-token");
        when(request.getCookies())
                .thenReturn(new Cookie[] {new Cookie("CF_Authorization", "cookie-token")});

        assertThat(resolver.resolve(request)).isEqualTo("header-token");
    }

    @Test
    void cookie_used_when_header_absent() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getHeader("Cf-Access-Jwt-Assertion")).thenReturn(null);
        when(request.getCookies())
                .thenReturn(new Cookie[] {new Cookie("CF_Authorization", "cookie-token")});

        assertThat(resolver.resolve(request)).isEqualTo("cookie-token");
    }

    @Test
    void blank_header_falls_through_to_cookie() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getHeader("Cf-Access-Jwt-Assertion")).thenReturn("   ");
        when(request.getCookies())
                .thenReturn(new Cookie[] {new Cookie("CF_Authorization", "cookie-token")});

        assertThat(resolver.resolve(request)).isEqualTo("cookie-token");
    }

    @Test
    void returns_null_when_neither_present() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getHeader("Cf-Access-Jwt-Assertion")).thenReturn(null);
        when(request.getCookies()).thenReturn(null);

        assertThat(resolver.resolve(request)).isNull();
    }

    @Test
    void ignores_unrelated_cookies() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getHeader("Cf-Access-Jwt-Assertion")).thenReturn(null);
        when(request.getCookies()).thenReturn(new Cookie[] {new Cookie("unrelated", "value")});

        assertThat(resolver.resolve(request)).isNull();
    }

    @Test
    void does_not_read_authorization_bearer_header() {
        // Authorization: Bearer is reserved for internal service JWTs, not CF Access.
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getHeader("Cf-Access-Jwt-Assertion")).thenReturn(null);
        when(request.getHeader("Authorization")).thenReturn("Bearer internal-token");
        when(request.getCookies()).thenReturn(null);

        assertThat(resolver.resolve(request)).isNull();
    }
}

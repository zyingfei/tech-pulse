package com.techpulse.starter.security;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;

/**
 * Reads the Cloudflare Access token from request metadata.
 *
 * <p>Cloudflare injects {@code Cf-Access-Jwt-Assertion} on every request it forwards to the origin.
 * Browsers that authenticated interactively also carry {@code CF_Authorization} as a cookie; the
 * header is preferred when both are present.
 *
 * <p>Notably, this resolver does <strong>not</strong> read the standard {@code Authorization:
 * Bearer} header — that channel is reserved for the internal service JWTs documented in {@code
 * docs/security/component-to-component-auth.md}, which run through a separate decoder with a
 * different issuer. Keeping the two channels disjoint prevents an internal token from being
 * accidentally accepted as a Cloudflare Access token.
 */
public final class CloudflareAccessBearerTokenResolver implements BearerTokenResolver {

    private static final String HEADER = "Cf-Access-Jwt-Assertion";
    private static final String COOKIE = "CF_Authorization";

    @Override
    public String resolve(HttpServletRequest request) {
        String header = request.getHeader(HEADER);
        if (header != null && !header.isBlank()) {
            return header;
        }
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (COOKIE.equals(cookie.getName())) {
                String value = cookie.getValue();
                if (value != null && !value.isBlank()) {
                    return value;
                }
            }
        }
        return null;
    }
}

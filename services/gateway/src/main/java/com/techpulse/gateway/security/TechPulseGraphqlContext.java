package com.techpulse.gateway.security;

import com.techpulse.starter.security.TechPulsePrincipal;

/**
 * DGS custom context exposing the authenticated caller to data fetchers.
 *
 * <p>{@code principal()} is null for anonymous requests (allowed on paths listed in {@code
 * techpulse.security.external-auth.anonymous-paths}).
 */
public record TechPulseGraphqlContext(TechPulsePrincipal principal) {

    public boolean isAuthenticated() {
        return principal != null;
    }
}

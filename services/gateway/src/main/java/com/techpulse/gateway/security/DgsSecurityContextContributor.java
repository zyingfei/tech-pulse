package com.techpulse.gateway.security;

import com.netflix.graphql.dgs.context.DgsCustomContextBuilder;
import com.techpulse.starter.security.TechPulsePrincipal;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

/**
 * Exposes the authenticated {@link TechPulsePrincipal} to DGS data fetchers.
 *
 * <p>Data fetchers receive the context via {@code DgsContext.getCustomContext(environment)} as a
 * {@link TechPulseGraphqlContext}. The {@code @Secured} / {@code @PreAuthorize} Spring Security
 * annotations continue to work directly on data fetcher methods because Spring Security's {@code
 * SecurityContextHolder} is still populated — this builder just lifts the principal onto the DGS
 * context so fetchers that prefer an explicit handle don't have to reach into {@code
 * SecurityContextHolder}.
 *
 * <p>Anonymous requests get an empty context with {@code principal()} null.
 */
@Component
public class DgsSecurityContextContributor
        implements DgsCustomContextBuilder<TechPulseGraphqlContext> {

    @Override
    public TechPulseGraphqlContext build() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof JwtAuthenticationToken jwtAuth
                && jwtAuth.getDetails() instanceof TechPulsePrincipal principal) {
            return new TechPulseGraphqlContext(principal);
        }
        return new TechPulseGraphqlContext(null);
    }
}

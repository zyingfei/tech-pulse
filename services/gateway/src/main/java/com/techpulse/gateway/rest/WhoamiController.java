package com.techpulse.gateway.rest;

import com.techpulse.starter.security.TechPulsePrincipal;
import java.time.Instant;
import java.util.List;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Diagnostic endpoint that reports whether (and how) the caller authenticated. Intended for the
 * operator smoke test during alpha bring-up and for the browser extension's auth-state probe.
 *
 * <p>Never returns the token itself — only claim subjects already deemed safe for logs (email,
 * subject, groups, expiry).
 */
@RestController
@RequestMapping("/api/auth")
public class WhoamiController {

    @GetMapping("/whoami")
    public WhoamiResponse whoami() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null
                || !authentication.isAuthenticated()
                || "anonymousUser".equals(authentication.getName())) {
            return WhoamiResponse.anonymous();
        }
        if (authentication instanceof JwtAuthenticationToken jwtAuth
                && jwtAuth.getDetails() instanceof TechPulsePrincipal principal) {
            return new WhoamiResponse(
                    true,
                    "cloudflare-access",
                    principal.email(),
                    principal.subject(),
                    principal.serviceToken(),
                    principal.groups(),
                    principal.issuedAt(),
                    principal.expiresAt());
        }
        // Some non-Cloudflare authentication produced a principal we don't
        // model. Report authenticated without leaking details.
        return new WhoamiResponse(
                true, "other", null, authentication.getName(), false, List.of(), null, null);
    }

    public record WhoamiResponse(
            boolean authenticated,
            String provider,
            String email,
            String subject,
            boolean serviceToken,
            List<String> groups,
            Instant issuedAt,
            Instant expiresAt) {
        static WhoamiResponse anonymous() {
            return new WhoamiResponse(false, "none", null, null, false, List.of(), null, null);
        }
    }
}

# ADR: Cloudflare Access + Tunnel as the alpha external perimeter

- **Status:** accepted
- **Date:** 2026-04-23
- **Context:** alpha is being prepared for homelab deployment with ≤ 20 testers. Today gateway is a NodePort on `30080` with zero auth. We need a perimeter before any traffic lands beyond the LAN.

## Decision

Cloudflare Access fronted by Cloudflare Tunnel is the sole external entry point to the TechPulse alpha cluster. Only the gateway is reachable via the tunnel; all other services run cluster-local.

The gateway validates the Cloudflare Access JWT (`Cf-Access-Jwt-Assertion` header or `CF_Authorization` cookie) using Spring Security `oauth2-resource-server` + `oauth2-jose` with a `NimbusJwtDecoder` configured against Cloudflare's JWKS.

## Three non-negotiables

1. **The gateway is the only externally reachable service.** No other service has a public hostname or NodePort reachable outside the cluster.
2. **The browser extension never stores Cloudflare service tokens.** Anything bundled into the extension is public; auth is always user-interactive.
3. **The dev-header bypass is profile-gated and impossible in alpha.** `SPRING_PROFILES_ACTIVE=alpha` + `allow-dev-header=true` refuses to start. Fail-fast in `TechPulseSecurityAutoConfiguration`.

## Alternatives considered

- **Self-hosted OIDC provider (Keycloak / Authentik)**: real auth, no vendor dep, but significantly more ops surface for an alpha with 20 users. Reconsider at beta if we outgrow Access.
- **VPN-only access (Tailscale / WireGuard)**: stricter but much worse UX for Chrome-extension-based alpha testers; they'd need to be on a VPN to get content annotated on every page visit.
- **Custom `OncePerRequestFilter` for CF Access JWT**: rejected in favor of Spring Security-native implementation (see [ADR-internal-service-jwt.md](ADR-internal-service-jwt.md) for the same reasoning applied to internal tokens).

## Consequences

**Positive:**
- Outbound-only `cloudflared`; no public ingress on the homelab.
- Deny-by-default — alpha testers must be explicitly allowlisted.
- Access JWT validation is standard Spring Security; integrates naturally with Netflix DGS `@Secured` on data fetchers.
- Stricter policy on `/admin/*` is a one-line add in Access.

**Negative:**
- Vendor dependency on Cloudflare. If Cloudflare is down, alpha is down.
- JWKS cache means a revoked key takes up to the cache TTL to take effect. Documented in [alpha-access.md](../../security/alpha-access.md).
- Preflight-cookie pitfall for the Chrome extension — must be explicitly configured at Access CORS. See [extension-cors.md](../../security/extension-cors.md).

## References

- [docs/security/alpha-access.md](../../security/alpha-access.md)
- [docs/security/threat-model-alpha.md](../../security/threat-model-alpha.md)
- bd issue: `tech-pulse-2c5o`
- Cloudflare Access validating JWTs: https://developers.cloudflare.com/cloudflare-one/access-controls/applications/http-apps/authorization-cookie/validating-json/
- Spring Security OAuth2 resource server JWT: https://docs.spring.io/spring-security/reference/servlet/oauth2/resource-server/jwt.html

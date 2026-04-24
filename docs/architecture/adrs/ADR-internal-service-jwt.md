# ADR: Short-lived RS256 JWTs for internal service-to-service authentication

- **Status:** accepted
- **Date:** 2026-04-23
- **Context:** today the 8 TechPulse services accept gRPC + HTTP calls from any pod with network reach. Inside the k3s network this is fine-ish, but it leaves every service equally exposed if any one of them is compromised. We want explicit caller identity + deny-by-default authorization without adopting a full service mesh.

## Decision

Every internal service-to-service call carries a short-lived RS256 JWT in an `x-techpulse-internal-auth` gRPC metadata key or REST header. Both issuer and verifier logic live in `techpulse-starter/src/main/java/com/techpulse/starter/security/internal/`; every service auto-wires the interceptors via `TechPulseSecurityAutoConfiguration`.

Token shape, TTL, key management, and the authorization matrix are fully documented in [component-to-component-auth.md](../../security/component-to-component-auth.md).

## Key points

- **Sub/aud/scope only.** The token's `sub` is the caller service name (`svc:gateway`); `aud` is the callee service (`svc:recommendation`); `scope` is an array of operation tokens. Authorization decisions use only these — never a nested delegation chain.
- **`act` claim for audit only.** When the gateway mints a token on behalf of a Cloudflare-Access-authenticated user, it stuffs `{type: cloudflare_access_user, sub, email}` into `act` for observability. Backends do not make authz decisions from `act`.
- **Deny-by-default matrix.** `component-policy.alpha.yml` enumerates allowed caller/callee/scope triples. Everything else is 403.
- **5-minute TTL.** Short enough to bound replay windows; long enough that clock skew is not an operational hazard.
- **Spring Security-native.** Second `JwtDecoder` (qualifier `internalJwtDecoder`) validates `iss=techpulse-alpha` so internal and Cloudflare Access tokens cannot be confused.

## Alternatives considered

- **mTLS everywhere (Linkerd / Istio / SPIFFE).** Right answer at beta, overkill for an alpha where one node runs everything. Tracked as a non-goal in `tech-pulse-0aba`.
- **Custom header with shared secret.** Simpler but:
  - No expiration
  - No audience binding — a leaked header is forever-valid against any callee
  - No caller identity — can't tell `gateway` from `insight` at the server
  Not worth the simplicity tradeoff.
- **Single long-lived JWT per service.** Mutes the TTL benefit without much operational gain. RS256 signing is cheap.

## Consequences

**Positive:**
- Every denied call shows up as a structured counter bump (`techpulse.security.authorization.denial`). Lateral-movement signal is observable.
- Adding a new allowed edge is a one-line YAML change in `component-policy.alpha.yml`.
- Spring Security-native: reuses the same `JwtAuthenticationProvider` + `JwtDecoder` abstractions as the external Cloudflare Access path, just with different iss/aud + a separate `BearerTokenResolver`.

**Negative:**
- Signing overhead on the gateway's hot path. Mitigated by signer reuse (single `JWSSigner` instance) + JWT in memory only, never persisted.
- Key rotation is manual in alpha. Rotation procedure + old/new key coexistence in the JWKS file is documented in the ops runbook.
- Operational complexity added to `techpulse-starter`. Auto-config is gated on `techpulse.security.internal.enabled` so services can opt out cleanly if needed for tests.

## References

- [docs/security/component-to-component-auth.md](../../security/component-to-component-auth.md)
- [docs/security/threat-model-alpha.md](../../security/threat-model-alpha.md) §T6, T7
- bd issue: `tech-pulse-2c5o`

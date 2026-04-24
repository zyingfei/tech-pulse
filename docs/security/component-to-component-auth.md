# Component-to-component authentication

**Status:** planned (feat/alpha-security — slices 4 + 5)
**Last updated:** 2026-04-23

## What this covers

Authentication and authorization between TechPulse's internal services. External perimeter security is in [alpha-access.md](alpha-access.md).

## Motivation

Today, internal gRPC + HTTP calls between the 8 Spring Boot services carry no caller identity. Any pod with network reach to `recommendation:9094` can call it. This is fine on a single-node k3s behind a tight firewall but is not a security boundary.

For alpha we add **explicit service identity via short-lived RS256 JWTs**. This is lighter than a full service mesh but gives every call a verifiable caller/callee/scope, and lets individual services enforce their own access policy.

## Shape

```text
gateway                                    recommendation
  │                                              │
  ├─ mint short-lived JWT ────────────┐          │
  │  iss=techpulse-alpha               │          │
  │  sub=svc:gateway                   │          │
  │  aud=svc:recommendation            │          │
  │  scope=[recommendation:read]       │          │
  │  act.type=cloudflare_access_user   │          │
  │  act.sub=<cf-sub> act.email=…      │          │
  │  request_id=req_...                │          │
  │  iat=… exp=iat+300s                │          │
  │                                    ▼          │
  └─ gRPC call                ─► x-techpulse-internal-auth ─►
                                               │
                                               ├─ verify signature (internal JWKS)
                                               ├─ verify aud == svc:recommendation
                                               ├─ verify iss == techpulse-alpha
                                               ├─ verify exp
                                               ├─ check caller allowed in policy
                                               ├─ check scope covers this RPC
                                               └─ populate InternalServicePrincipal
```

## Token shape

```json
{
  "iss": "techpulse-alpha",
  "sub": "svc:gateway",
  "aud": "svc:recommendation",
  "scope": ["recommendation:read"],
  "act": {
    "type": "cloudflare_access_user",
    "sub": "cf-sub",
    "email": "user@example.com"
  },
  "request_id": "req_7f3c…",
  "iat": 1777070000,
  "exp": 1777070300
}
```

- TTL: 5 minutes (default; configurable via `techpulse.security.internal.ttl`).
- Signing: RS256.
- Clock skew tolerance: 30 seconds.
- No nested JWT delegation chains — the `act` claim captures the original Cloudflare Access user for audit/observability, but is not trusted for authorization decisions; authorization is always based on `sub` (caller service) + `aud` + `scope`.

## Implementation

Shared code lives in `techpulse-starter/src/main/java/com/techpulse/starter/security/internal/`:

- `InternalServiceJwtSigner` — RS256 signing via Nimbus.
- `InternalServiceJwtDecoder` — second `JwtDecoder` bean, qualified `@Qualifier("internalJwtDecoder")`. Keyed on `iss=techpulse-alpha` so internal tokens never collide with Cloudflare Access tokens.
- `GrpcInternalAuthClientInterceptor` — outbound gRPC, mints + attaches `x-techpulse-internal-auth` Metadata.
- `GrpcInternalAuthServerInterceptor` — inbound gRPC, verifies + populates `Context`.
- `HttpInternalAuthClientFilter` — outbound REST (WebClient `ExchangeFilterFunction`).
- `InternalServicePrincipal` — record: `callerService`, `audience`, `scopes`, `actor`, `requestId`.

Auto-wired by `TechPulseSecurityAutoConfiguration` when `techpulse.security.internal.enabled=true`. Each service declares its name (defaults to `${OTEL_SERVICE_NAME}`) and which calls it makes:

```yaml
techpulse:
  security:
    service-name: gateway
    internal:
      enabled: true
      issuer: techpulse-alpha
      private-key-env: TECHPULSE_INTERNAL_JWT_PRIVATE_KEY
      public-jwks-uri: file:/etc/techpulse/security/internal-jwks.json
      ttl-seconds: 300
      clock-skew-seconds: 30
      outbound:
        recommendation:
          audience: svc:recommendation
          scopes: [recommendation:read]
        entity-catalog:
          audience: svc:entity-catalog
          scopes: [entity:read]
```

## Authorization matrix

Deny-by-default. Allowed edges live in `techpulse-starter/src/main/resources/component-policy.alpha.yml`:

| Caller            | Callee            | Allowed operations / scopes |
|-------------------|-------------------|-----------------------------|
| `gateway`         | `recommendation`  | `recommendation:read`       |
| `gateway`         | `entity-catalog`  | `entity:read`               |
| `gateway`         | `graph-adjacency` | `graph:read`                |
| `gateway`         | `trend-signal`    | `trend:read`                |
| `gateway`         | `streaming-signal`| `event:write`               |
| `gateway`         | `insight`         | `insight:read`              |
| `insight`         | `recommendation`  | `recommendation:read`       |
| `insight`         | `entity-catalog`  | `entity:read`               |
| `insight`         | `graph-adjacency` | `graph:read`                |
| `insight`         | `trend-signal`    | `trend:read`                |
| `admin-service`   | all (HTTP REST)   | admin-only endpoints only   |
| anything else     | anything else     | **deny**                    |

The `pipeline-runner` writes directly to Postgres for batch backfill and does not currently go through these services, so it is not in the matrix for alpha.

`ComponentAuthorizationInterceptor` enforces the matrix on both gRPC (server interceptor, keyed on RPC method → scope) and HTTP (request filter, keyed on path → scope).

## Key management

Alpha keeps it simple:

- One RS256 keypair per cluster (not per service). The private key lives in a k8s Secret mounted as an env var (`TECHPULSE_INTERNAL_JWT_PRIVATE_KEY`). The corresponding public JWKS file is mounted read-only into every Java service pod at `/etc/techpulse/security/internal-jwks.json`.
- Rotation: manual, documented in the ops runbook. Both old and new keys are kept in the JWKS file for the rotation window.

Beta will move to per-workload identities (SPIFFE) — tracked in `tech-pulse-0aba`.

## Observability

Covered in slice 7. Each verification emits a Micrometer Observation span and a counter tag set:

- `techpulse.security.internal.verify` span
- `techpulse.security.internal.auth{result, reason, caller, callee}` counter
- `techpulse.security.authorization.denial{caller, callee, rpc}` counter

Nothing sensitive is logged — never the token body, only `caller`, `callee`, `request_id`, and the decision.

## What this deliberately doesn't cover

- mTLS — alpha runs on a private K3s network behind Cloudflare Tunnel; mTLS is tracked as a beta non-goal.
- Per-user product authorization — the `act` claim is observability only. Product-level "can user X see entity Y" lives elsewhere.
- Delegation chains — we do not re-sign tokens through multiple hops. The gateway is the only service that mints with a Cloudflare Access user in `act`; backends only verify.

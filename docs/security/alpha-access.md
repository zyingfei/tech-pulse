# Alpha Access — external perimeter

**Status:** planned (feat/alpha-security)
**Last updated:** 2026-04-23

## What this covers

This doc describes the security boundary between the public internet and a running TechPulse alpha cluster. Internal component-to-component security is covered in [component-to-component-auth.md](component-to-component-auth.md).

## Three non-negotiables

1. **The gateway is the only externally reachable service.** `recommendation`, `entity-catalog`, `graph-adjacency`, `trend-signal`, `streaming-signal`, `insight`, `admin-service`, Postgres, Redis, Meilisearch, and Redpanda are **never** exposed outside the cluster.
2. **The browser extension never stores Cloudflare service tokens, client IDs, or client secrets.** Anything bundled into the extension is public. Auth is always user-interactive via Cloudflare Access.
3. **The dev-header auth bypass is profile-gated and must be impossible in alpha.** A gateway booted with `SPRING_PROFILES_ACTIVE=alpha` and `techpulse.security.external-auth.allow-dev-header=true` refuses to start. This is a fail-fast check in `TechPulseSecurityAutoConfiguration`, not a runtime branch.

## Shape

```text
User / Chrome extension
        ↓
Cloudflare Access (deny-by-default: email allowlist for alpha)
        ↓
Cloudflare Tunnel (outbound-only cloudflared → Cloudflare edge)
        ↓
TechPulse gateway (Spring Security resource-server: validates Cf-Access-Jwt-Assertion)
        ↓ (internal short-lived JWTs — see component-to-component-auth.md)
recommendation / entity-catalog / graph / trend / streaming / insight / admin
```

## Exposed hostnames

```text
alpha.techpulse.<domain>          → gateway:8080
admin-alpha.techpulse.<domain>    → gateway:8080  (stricter Access policy on /admin/*)
```

All UI + extension API traffic lands on the primary hostname to avoid cross-origin pain:

```text
GET  /
POST /graphql
GET  /api/browser/config
POST /api/browser/annotate-page
POST /api/browser/events:batch
GET  /api/auth/whoami
```

## Cloudflare Access

Each hostname is a self-hosted Cloudflare Access application. Deny-by-default; Allow policies list explicit alpha testers.

Strict policy for admin paths:
- Allow: admin email/group only
- Session duration: ≤ 1h
- MFA: required (WebAuthn / TOTP)

## Gateway validation

Spring Security `oauth2-resource-server` with a Nimbus `JwtDecoder` configured against Cloudflare's JWKS:

```
jwk-set-uri = <team-domain>/cdn-cgi/access/certs
issuer      = <team-domain>
audience    = <Access application AUD tag>
algorithm   = RS256
```

A custom `CloudflareAccessBearerTokenResolver` reads `Cf-Access-Jwt-Assertion` (header) or `CF_Authorization` (cookie). It does **not** read `Authorization: Bearer` — that channel is reserved for internal service JWTs.

Claims → `TechPulsePrincipal` mapping is done in `CloudflareAccessJwtAuthenticationConverter`:

```text
email             → principal.email
sub               → principal.subject
type == "service_token"  → principal.serviceToken = true, authority ROLE_SERVICE_TOKEN
type == "app" (default)  → authority ROLE_USER
groups            → authority ROLE_<group>
```

DGS data fetchers read the principal from custom data-fetcher context.

## Profile matrix

| Profile  | Mode              | allow-dev-header | required |
|----------|-------------------|------------------|----------|
| `alpha`  | `cloudflare-access` | **false** (enforced) | **true** |
| `local`  | `dev-header`      | true             | false    |
| (unset)  | `disabled`        | n/a              | false    |

`/actuator/health` and `GET /api/browser/config` are always anonymous.

## Browser extension

- `BrowserConfigResponse.backendBaseUrl` drives the extension's base URL at bootstrap.
- Fetch uses `credentials: "include"` so `CF_Authorization` cookie is sent on subsequent requests.
- On 401, the extension surfaces a "Sign in to TechPulse Alpha" inline card. The link opens `https://alpha.techpulse.<domain>` in a new tab; after the user authenticates, the extension retries the last failed request once on the next `visibilitychange`.
- Chrome-extension CORS against an Access-protected origin has a preflight-cookie pitfall documented separately in [extension-cors.md](extension-cors.md).

## Firewall posture

```text
Inbound:   block all public inbound to the origin host
Outbound:  allow cloudflared egress (TCP/UDP 7844)
           allow package + container-registry egress as needed
           no direct public DB/cache ingress ever
```

## What this deliberately doesn't cover

See the umbrella bd issue `tech-pulse-0aba` and [the non-goals section of the plan](../..). In particular: live tunnel bring-up (ops task after merge), Terraform for Cloudflare config, mTLS between internal services, SCIM / device posture / per-user product authz, and any frontend UI beyond the extension sign-in banner.

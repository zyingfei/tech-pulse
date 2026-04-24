# Alpha threat model

**Status:** planned (feat/alpha-security)
**Last updated:** 2026-04-23
**Scope:** the TechPulse alpha deployment fronted by Cloudflare Access and Tunnel. Homelab k3s cluster behind a residential NAT. ≤ 20 alpha testers.

## Trust boundaries

```text
┌──────── Internet ────────┐
│  anonymous attacker      │       ← untrusted
└──────────────────────────┘
             │
┌──────── Cloudflare ──────┐
│  Access (deny-by-default)│       ← trusted boundary
│  Tunnel egress from origin│
└──────────────────────────┘
             │
┌──────── Alpha cluster ───┐
│  gateway (only ext-reachable) │ ← TechPulse code; trusted but still enforces authz
│  internal services            │
│  Postgres / Redis / Meili     │
└──────────────────────────┘
```

## Assets

- User browsing signals (URLs, selected text, annotations) sent via `/api/browser/*`
- Alpha user identity (email) via Cloudflare Access
- Service-to-service inter-cluster traffic
- Cluster secrets (Cloudflare tunnel credentials, internal JWT signing key, Postgres passwords)

## In-scope threats

### T1 — External anonymous attacker hits alpha origin directly

**Vector:** attacker discovers the homelab's public IP and tries to reach gateway/postgres/redis directly.
**Mitigation:** firewall blocks all inbound public traffic to the origin host. `cloudflared` makes outbound-only connections to Cloudflare edge. Gateway has no routable public IP.
**Residual risk:** misconfiguration of the host firewall. Covered by ops runbook + a smoke check in [alpha-access.md](alpha-access.md).

### T2 — External attacker bypasses Cloudflare Access

**Vector:** attacker somehow gets a valid-looking request to the origin without going through Access.
**Mitigation:** gateway validates `Cf-Access-Jwt-Assertion` on every non-anonymous path. In `alpha` profile the filter is `required=true`; missing or invalid → 401. Issuer + audience + signature + expiry all checked. JWKS is cached with bounded TTL, fail-closed on fetch error.
**Residual risk:** compromised Cloudflare Access signing key. Detection: JWKS rotation monitoring (beta).

### T3 — Dev-header bypass leaks into alpha

**Vector:** gateway booted with `allow-dev-header=true` in alpha by mistake.
**Mitigation:** `TechPulseSecurityAutoConfiguration` fail-fast check — startup refuses when `SPRING_PROFILES_ACTIVE=alpha` + `allow-dev-header=true`. Covered by `TechPulseSecurityAutoConfigurationTest`.
**Residual risk:** someone edits `application.yml` to hardcode `mode=dev-header` in the alpha profile. Mitigation: PR review + ADR language calling it out.

### T4 — Compromised / reverse-engineered Chrome extension

**Vector:** attacker pulls the extension ID from the Chrome store, ships a look-alike, and extracts any secret bundled in it.
**Mitigation:** **the extension never stores a Cloudflare service token, client ID, or client secret.** Auth is always user-interactive via Cloudflare Access; the `CF_Authorization` cookie lives in the user's browser, not the extension code. Extension README documents this as non-negotiable; CI grep-check blocks accidental reintroduction.
**Residual risk:** an alpha tester with a legitimately authenticated browser installs a malicious extension that exfiltrates the cookie. This is a user-device-compromise scenario, not solved at the server; Access session TTL limits damage window.

### T5 — Preflight OPTIONS bypasses Access CORS

**Vector:** extension makes a cross-origin fetch to `/api/browser/annotate-page`. Preflight fails because browsers don't send cookies on `OPTIONS`, and Access returns 403. Attacker tries to exploit the mismatch.
**Mitigation:** Cloudflare Access CORS settings explicitly allow the extension origin with `allow_credentials=true`, method/header allowlist. Extension fetches use `credentials: "include"`. See [extension-cors.md](extension-cors.md).
**Residual risk:** Access CORS misconfiguration — acceptance checklist is run against the live tunnel before declaring alpha open.

### T6 — Lateral movement between internal services

**Vector:** one internal service (say, `insight`) is compromised via a dependency vuln. Attacker tries to call `admin-service` or `streaming-signal` from that pod.
**Mitigation:** internal service JWTs with deny-by-default authorization matrix. `insight` has no scope on `admin-service` or `streaming-signal`; calls are rejected at the server interceptor. Tokens are short-lived (5 min) and audience-scoped — a token stolen from one service cannot be replayed against a different one.
**Residual risk:** stolen signing key (mitigated by key rotation + separate k8s secret + RBAC on the secret). Also: attacker stays within `insight`'s allowed callees (`recommendation`, `entity-catalog`, `graph-adjacency`, `trend-signal`). Monitored via `techpulse.security.authorization.denial` counter.

### T7 — Token replay

**Vector:** attacker captures a valid internal JWT and replays it.
**Mitigation:** 5-minute TTL, `exp` enforced on every verify, audience-scoped, ties to TLS-at-edge via Tunnel. No nonce tracking in alpha — replay window is bounded by TTL.
**Residual risk:** replay within 5 minutes from a colluding service. Acceptable for alpha; beta adds mTLS at internal hops.

### T8 — Admin path abuse

**Vector:** a non-admin alpha user tries to reach admin surfaces.
**Mitigation:** `admin-alpha.techpulse.<domain>` has a separate, stricter Access policy (admin email/group only, MFA, short session). `/admin/*` on the primary hostname is also Access-gated at the Access layer.
**Residual risk:** admin email is phished. Session TTL + MFA narrow the window.

### T9 — Secrets leak through logs / traces / spans

**Vector:** an eager logger prints `Cf-Access-Jwt-Assertion` or the internal JWT.
**Mitigation:** never log token bodies. The Observation span helper (`observeStage`) enforces a low-cardinality allowlist of tag keys — JWT bodies can't end up as attributes. Code review checks: no `log.info(..., token)`, no `span.lowCardinalityKeyValue("token", ...)`. Slice 7 adds explicit tests that the security observability spans carry only claim subjects, not token bytes.

### T10 — Extension side-channels user data

**Vector:** the extension captures user data and sends it to an attacker origin.
**Mitigation:** extension MV3 manifest pins exactly the TechPulse alpha host in `host_permissions`; CSP blocks inline scripts and eval; the extension store-review process is the compensating control for a malicious build. Not fully mitigated server-side.

## Out of scope for alpha (tracked in `tech-pulse-0aba`)

- Multi-tenant isolation
- Compromised Cloudflare account (attacker rewrites Access policy)
- Denial-of-service at the Cloudflare edge
- Supply-chain attacks on the Java build (`techpulse-starter` or Spring Boot upstream)
- Physical access to the homelab

## Monitoring expectations (slice 7)

We should see, within one week of alpha open:

- Non-zero `techpulse.security.access.auth{result=failure, reason=*}` — expected baseline from scanner traffic blocked at Access edge.
- Near-zero `techpulse.security.internal.auth{result=failure}` — any spike is a real lateral-movement signal.
- Near-zero `techpulse.security.authorization.denial` — spikes indicate either a bug in the matrix or an actual unauthorized caller.

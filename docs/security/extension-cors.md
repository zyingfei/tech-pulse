# Cloudflare Access CORS for the Chrome extension

**Status:** planned (feat/alpha-security — slice 6.5)
**Last updated:** 2026-04-23

## Why this doc exists

A Chrome extension calling `https://alpha.techpulse.<domain>/api/browser/*` is making a cross-origin request from `chrome-extension://<extension-id>` to an origin protected by Cloudflare Access. That combination has one consistent operational trap that deserves a dedicated runbook: **preflight `OPTIONS` requests fail unless Access CORS is explicitly configured.**

## The preflight-cookie trap

Cloudflare Access grants a session cookie (`CF_Authorization`) after the user signs in. For subsequent API calls, Access accepts that cookie (or the `Cf-Access-Jwt-Assertion` header) and forwards the request to the origin.

Browsers issue a CORS preflight `OPTIONS` request before certain cross-origin fetches. **Browsers do not attach cookies on preflight.** Access, seeing an unauthenticated `OPTIONS`, returns `403`. The real request is never made.

This manifests as the extension silently failing to call any `/api/browser/*` endpoint even though direct browser navigation to `alpha.techpulse.<domain>` works fine for the same user.

## Required Access CORS configuration

On each Access application that protects `/api/browser/*`, set:

```yaml
cors:
  allowed_origins:
    - chrome-extension://* # temporary alpha unblock
  allowed_methods:
    - GET
    - POST
    - OPTIONS
  allowed_headers:
    - Content-Type
    - X-TechPulse-Request-Id
  allow_credentials: true
  max_age: 600
```

The broad `chrome-extension://*` origin is a temporary alpha unblock for unpacked
builds. The extension ID is visible in `chrome://extensions` with developer mode
on. Before beta, make the internal alpha build deterministic by setting `key` in
the manifest and replace the wildcard with `chrome-extension://<alpha-extension-id>`.

## Required extension fetch pattern

```js
fetch(`${backendBaseUrl}/api/browser/annotate-page`, {
  method: "POST",
  credentials: "include",                 // essential — sends CF_Authorization
  headers: {
    "Content-Type": "application/json",
    "X-TechPulse-Request-Id": requestId,
  },
  body: JSON.stringify(payload),
});
```

`credentials: "include"` is load-bearing. Without it, the `CF_Authorization` cookie never leaves the browser and the extension will always look unauthenticated.

## Unauthenticated / expired session handling

When the user hasn't authenticated yet (or the session expired), the real request returns 401 from the gateway (Spring Security `oauth2-resource-server` with `required=true` in the `alpha` profile). The extension handles this per slice 6:

1. Show the "Sign in to TechPulse Alpha" inline card.
2. Link opens `https://alpha.techpulse.<domain>` in a new tab.
3. After the user returns to the extension tab, retry the last failed request once on `visibilitychange`.

## Acceptance checklist (run against the live tunnel)

- [ ] `curl -i -X OPTIONS https://alpha.techpulse.<domain>/api/browser/annotate-page \
  -H "Origin: chrome-extension://<alpha-extension-id>" \
  -H "Access-Control-Request-Method: POST" \
  -H "Access-Control-Request-Headers: Content-Type,X-TechPulse-Request-Id"`
  returns 200 with the expected `Access-Control-Allow-Origin`, `Access-Control-Allow-Methods`, `Access-Control-Allow-Headers`, and `Access-Control-Allow-Credentials: true` headers.

- [ ] Authenticated `POST /api/browser/annotate-page` from the extension succeeds.

- [ ] An unauthenticated request (Access session cleared) produces the `auth-needed` state the extension handles via slice 6.

- [ ] CI grep-check on the built extension bundle finds none of: `CF-Access-Client-Id`, `CF-Access-Client-Secret`, `CLIENT_ID`, `CLIENT_SECRET`.

## Why not solve this server-side in Spring

`ServletCorsConfiguration` already sets `allowCredentials=false` on `/api/browser/**` so Spring doesn't fight the extension over origin. The CORS decision that matters for alpha is made by **Cloudflare Access at the edge, not the origin** — the preflight never reaches the origin if Access rejects it. That's why this is an Access-config problem first and a Spring problem never.

## References

- Cloudflare Access CORS docs: https://developers.cloudflare.com/cloudflare-one/access-controls/applications/http-apps/authorization-cookie/cors/
- [alpha-access.md](alpha-access.md)
- [ADR-alpha-cloudflare-access.md](../architecture/adrs/ADR-alpha-cloudflare-access.md)
- bd umbrella for live bring-up: `tech-pulse-0aba`

# Cloudflare Access policies — templates

Two self-hosted Access applications are created for the alpha cluster. Policies are deny-by-default; only allowlisted alpha testers reach the origin.

## App 1 — TechPulse alpha (standard users + extension)

**Application name:** `TechPulse alpha`
**Application domain:** `alpha.techpulse.<domain>`
**Session duration:** 8 hours
**Application type:** Self-hosted

### Policies

```yaml
policies:
  - name: "Alpha testers"
    decision: allow
    include:
      - emails:
          - your.email@example.com
          - alpha-tester-1@example.com
          - alpha-tester-2@example.com
        # Optional: swap for an Azure AD / Google Workspace group once SCIM
        # sync is in place (tracked in tech-pulse-0aba).
```

### CORS configuration (required for the Chrome extension)

```yaml
cors:
  allowed_origins:
    - chrome-extension://<alpha-extension-id>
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

Why these settings matter — see [../../docs/security/extension-cors.md](../../docs/security/extension-cors.md).

## App 2 — TechPulse admin alpha (stricter)

**Application name:** `TechPulse admin alpha`
**Application domain:** `admin-alpha.techpulse.<domain>`
**Session duration:** 1 hour
**Application type:** Self-hosted

### Policies

```yaml
policies:
  - name: "Admin only"
    decision: allow
    include:
      - emails:
          - your.email@example.com
    require:
      - auth_method:
          # Require MFA (WebAuthn preferred; TOTP is acceptable).
          - mfa
```

No extension CORS configuration needed here; the admin surface is accessed from a regular browser tab.

## Capturing the AUD tag

Each application has a unique *Application Audience (AUD) tag*. Open the app in the Zero Trust dashboard → Overview → copy the AUD. Inject into the gateway as `CLOUDFLARE_ACCESS_AUD` via a k8s Secret.

The gateway verifies this AUD against the `aud` claim in every incoming Access JWT. A wrong or missing AUD → 401.

## Add / remove testers

- Add: edit the policy's `emails:` list, save. Effective within a minute.
- Remove: same; existing cookies invalidate on next verification cycle (≤ session duration; can be forced via `Revoke session` in the dashboard).

## Audit

Zero Trust → Logs → Access → filter by application. Each auth decision (allow / block / challenge) is logged with email, country, device posture, and method. Export as CSV for alpha retro reviews.

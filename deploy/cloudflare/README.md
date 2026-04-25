# Cloudflare Access + Tunnel for TechPulse alpha

Runbook for bringing up the external perimeter for a TechPulse alpha cluster. This is a docs + scaffolds drop — the actual tunnel/bring-up is operator work tracked in bd issue `tech-pulse-0aba`.

> **Two paths, pick one.** This file is the click-through runbook (CLI + Zero Trust dashboard). [terraform/](terraform/README.md) is the IaC alternative — same resources, but managed via the `cloudflare/cloudflare` provider so changes are reviewable in PRs. Running both diverges live state from one source of truth.

See the design docs:

- [docs/security/alpha-access.md](../../docs/security/alpha-access.md) — architecture
- [docs/security/extension-cors.md](../../docs/security/extension-cors.md) — extension CORS
- [docs/architecture/adrs/ADR-alpha-cloudflare-access.md](../../docs/architecture/adrs/ADR-alpha-cloudflare-access.md) — decision record

## Prerequisites

- Cloudflare account with Access and Tunnel entitlements.
- A verified domain managed by Cloudflare (`<domain>` below).
- `cloudflared` installed (≥ `2024.11.0`).
- `cloudflared` ≥ `2025.7.0` in the k3s tunnel Deployment if using
  Workers VPC / `backend_mode = "pages-worker"`.
- `kubectl` access to the alpha k3s cluster.

## 1. Create the tunnel

```bash
cloudflared tunnel login
cloudflared tunnel create techpulse-alpha
# → writes ~/.cloudflared/<tunnel-uuid>.json
```

Move the credentials JSON into the cluster as a k8s Secret:

```bash
kubectl create secret generic cloudflared-creds \
  --namespace=techpulse \
  --from-file=credentials.json=$HOME/.cloudflared/<tunnel-uuid>.json
```

## 2. Bind hostnames

```bash
cloudflared tunnel route dns techpulse-alpha alpha.techpulse.<domain>
cloudflared tunnel route dns techpulse-alpha admin-alpha.techpulse.<domain>
```

## 3. Configure the tunnel

Copy [tunnel.example.yml](tunnel.example.yml) to `tunnel.yml`, fill in `<tunnel-uuid>` and `<domain>`, then mount it via the `cloudflared` Deployment in `deploy/k3s/cloudflared.yaml`.

Validate before applying:

```bash
cloudflared tunnel ingress validate --config tunnel.yml
cloudflared tunnel ingress rule --config tunnel.yml \
  https://alpha.techpulse.<domain>/api/browser/annotate-page
```

## 4. Create Access applications

Per the template in [access-policies.example.md](access-policies.example.md), create two self-hosted applications in the Cloudflare Zero Trust dashboard:

1. **TechPulse alpha** — `alpha.techpulse.<domain>`, standard allowlist policy.
2. **TechPulse admin alpha** — `admin-alpha.techpulse.<domain>`, stricter policy with MFA + short session.

On each app, configure CORS settings per [extension-cors.md](../../docs/security/extension-cors.md) before handing the URL to any alpha tester using the Chrome extension.

## 5. Capture the Access AUD tag

Each Access application has a unique *Application Audience* tag. Capture both:

```bash
# Zero Trust → Access → Applications → TechPulse alpha → Overview → Application Audience (AUD) tag
export CLOUDFLARE_ALPHA_ACCESS_AUD=<copy-from-dashboard>
export CLOUDFLARE_ADMIN_ACCESS_AUD=<copy-from-dashboard>
```

Also capture the team domain:

```bash
export CLOUDFLARE_TEAM_DOMAIN=https://<team>.cloudflareaccess.com
```

Inject both into the gateway as env vars via the k3s ConfigMap / Secret of your choice:

```yaml
env:
  - name: CLOUDFLARE_TEAM_DOMAIN
    valueFrom:
      secretKeyRef:
        name: cloudflare-access
        key: team-domain
  - name: CLOUDFLARE_ACCESS_AUDS
    valueFrom:
      secretKeyRef:
        name: cloudflare-access
        key: audiences
```

## 6. Apply cluster manifests

```bash
kubectl apply -k deploy/k3s
```

The `cloudflared` Deployment pulls `credentials.json` from the secret created in step 1 and reads `tunnel.yml` from a ConfigMap generated from [tunnel.example.yml](tunnel.example.yml).

## 7. Smoke test

Run the extension-CORS acceptance checklist from [extension-cors.md](../../docs/security/extension-cors.md), plus:

```bash
# Direct origin should be unreachable from the public internet
curl -I --max-time 5 http://<homelab-wan-ip>:30080 || echo "expected: unreachable"

# Tunnel hostname reaches the gateway
curl -I https://alpha.techpulse.<domain>/actuator/health

# Unauthenticated /api/browser/annotate-page is 401
curl -i https://alpha.techpulse.<domain>/api/browser/annotate-page \
  -X POST -H 'Content-Type: application/json' -d '{}'
# → expect HTTP/1.1 401 (Access) or HTTP/1.1 302 to login flow

# Whoami returns false when anonymous
curl -s https://alpha.techpulse.<domain>/api/auth/whoami
# → {"authenticated": false, "provider": "none"}
```

## 8. Close the loop

Once live, tick items in `tech-pulse-0aba` and attach screenshots of the Access policy + the `curl` smoke outputs to the bd issue note.

## Rollback

The blast radius of this setup is narrow: disabling the `cloudflared` Deployment shuts off all external access instantly; the gateway itself is unchanged except for profile-gated security. In an emergency:

```bash
kubectl --namespace=techpulse scale deploy/cloudflared --replicas=0
```

That immediately revokes external access without touching the gateway pods.

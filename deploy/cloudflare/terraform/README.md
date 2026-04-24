# Cloudflare Access + Tunnel — Terraform module

Manages the alpha external perimeter as code: one Cloudflare Tunnel,
two Access applications (alpha + admin), one access policy each, and
the proxied DNS records that point at the tunnel.

This is the IaC alternative to the click-through runbook in
[../README.md](../README.md). Pick one — running both diverges the live
state from one source of truth.

## What this module owns

| Resource                                                    | Purpose                                                          |
|-------------------------------------------------------------|------------------------------------------------------------------|
| `cloudflare_zero_trust_tunnel_cloudflared.alpha`            | The tunnel itself.                                               |
| `cloudflare_zero_trust_tunnel_cloudflared_config.alpha`     | Remotely-managed ingress (alpha + admin + 404 catch-all).        |
| `cloudflare_zero_trust_access_application.{alpha,admin}`    | Two self-hosted Access apps. Alpha carries CORS for the extension.|
| `cloudflare_zero_trust_access_policy.{alpha_testers,admin_only}` | Email allowlists; admin requires MFA.                       |
| `cloudflare_zero_trust_device_posture_rule.firewall_enabled` | Admin posture check requiring firewall enabled on macOS + Windows. |
| `cloudflare_zero_trust_device_posture_rule.os_version_{mac,windows}` | Admin posture checks for minimum OS versions.             |
| `cloudflare_dns_record.{alpha,admin}`                       | Proxied CNAMEs to `<tunnel-id>.cfargotunnel.com`.                |

## Device posture

The admin Access policy requires MFA plus device posture. It checks that
the local firewall is enabled on macOS and Windows devices, and that the
device OS version meets the platform minimum. macOS defaults to
`var.min_macos_version = "14.0.0"` and Windows defaults to
`var.min_windows_version = "10.0.22000"`.

What it does **not** own: the Cloudflare account, the zone, your IdP
config, or the cloudflared Deployment in k3s. The deployment still lives
in [../../k3s/cloudflared.yaml](../../k3s/cloudflared.yaml).

## Migration: locally-managed → remotely-managed

The original [tunnel.example.yml](../tunnel.example.yml) wires
cloudflared with a `--config` flag and a mounted ConfigMap. This module
takes the remotely-managed path: cloudflared runs with `--token <token>`
and pulls ingress rules from the Cloudflare API.

After `terraform apply` the migration is:

1. `terraform output -raw tunnel_token` → store in a k8s secret.
2. Patch `deploy/k3s/cloudflared.yaml` to drop the `--config` flag and
   the `tunnel.yml` ConfigMap mount; pass `--token` from the secret.
3. Restart the cloudflared Deployment.
4. The `tunnel.yml` ConfigMap is now obsolete; delete it.

Track the manifest patch as a follow-up commit; this module is k8s-agnostic.

## Plan-only validation (no credentials needed)

```bash
docker run --rm -v "$PWD:/work" -w /work hashicorp/terraform:1.9 init -backend=false
docker run --rm -v "$PWD:/work" -w /work hashicorp/terraform:1.9 validate
docker run --rm -v "$PWD:/work" -w /work hashicorp/terraform:1.9 fmt -check
```

`validate` only checks schema + interpolation against the locked
provider version (5.18.0). It does not call the Cloudflare API.

## Apply (operator)

Prereqs:

- An API token with `Account.Cloudflare Tunnel:Edit`,
  `Account.Access: Apps and Policies:Edit`, `Zone.DNS:Edit` for the zone.
- `terraform >= 1.6` locally (or use the docker image).

```bash
cp terraform.tfvars.example terraform.tfvars   # fill in
export CLOUDFLARE_API_TOKEN=...
export TF_VAR_tunnel_secret=$(head -c 32 /dev/urandom | base64)

terraform init
terraform plan -out plan.tfplan
terraform apply plan.tfplan
```

Then capture outputs (each is marked `sensitive` and won't echo in plan logs):

```bash
terraform output -raw tunnel_token | kubectl -n techpulse create secret generic cloudflared-token --from-file=token=/dev/stdin
terraform output -raw alpha_aud    | kubectl -n techpulse create secret generic cloudflare-access --from-file=aud=/dev/stdin
```

Inject those into the gateway as env vars; never paste the values into a YAML manifest, ConfigMap, or shell history.

> **State file warning.** `terraform.tfstate` contains `tunnel_secret` in cleartext. Treat the file like a credential: never commit it (gitignore enforces this), keep it on an encrypted disk, and promote to a remote backend with at-rest encryption + access logging before sharing with a second operator.

Team domain (`CLOUDFLARE_TEAM_DOMAIN`) is not provisioned by this module —
it's a Zero Trust org property set once during onboarding. Capture it
once from the Zero Trust dashboard and store it alongside the AUD.

## Importing an already-live tunnel

If the live tunnel was brought up via the click-through runbook before
this module was written, import the existing state instead of
re-creating:

```bash
# 1. Get the existing tunnel ID + Access app IDs from the Zero Trust dashboard
#    (Networks → Tunnels → tunnel → Overview → ID;
#     Access → Applications → app → Overview → Application ID).

terraform import cloudflare_zero_trust_tunnel_cloudflared.alpha            <account-id>/<tunnel-id>
terraform import cloudflare_zero_trust_tunnel_cloudflared_config.alpha     <account-id>/<tunnel-id>
terraform import cloudflare_zero_trust_access_application.alpha            <account-id>/<alpha-app-id>
terraform import cloudflare_zero_trust_access_application.admin            <account-id>/<admin-app-id>
terraform import cloudflare_zero_trust_access_policy.alpha_testers         <account-id>/<alpha-policy-id>
terraform import cloudflare_zero_trust_access_policy.admin_only            <account-id>/<admin-policy-id>
terraform import cloudflare_dns_record.alpha                               <zone-id>/<alpha-record-id>
terraform import cloudflare_dns_record.admin                               <zone-id>/<admin-record-id>
```

Then `terraform plan` — the diff is the gap between the live state and
this module. Iterate on `terraform.tfvars` and the `.tf` files until the
plan is empty, then this module owns the resources for real.

The `tunnel_secret` cannot be read back from Cloudflare; on import,
generate a fresh one (`head -c 32 /dev/urandom | base64`) and supply it
via `TF_VAR_tunnel_secret`. The next `terraform apply` will rotate it.
For the `--token` workflow that's a no-op (token is fetched separately).

## State backend

Default state lives in `terraform.tfstate` next to the module — fine for
a single operator. Promote to a remote backend (S3, Cloudflare R2 via S3
API, GCS, Terraform Cloud) before adding a second operator to avoid
state-corruption races.

## Not yet covered

- SCIM group sync for the email allowlist (`tech-pulse-0aba` checkbox).
- Multi-environment workspaces (alpha/staging/prod) — module currently
  ships one alpha workspace; add `terraform workspace` if/when needed.

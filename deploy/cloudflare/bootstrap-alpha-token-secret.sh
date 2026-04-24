#!/usr/bin/env bash
# Bootstrap the alpha cluster's `cloudflared-token` Secret from Terraform
# state.
#
# Run this ONCE before rolling the cloudflared Deployment onto the new
# remotely-managed-tunnel shape (see deploy/k3s/cloudflared.yaml). The
# Secret is stable across `terraform apply` runs — rotate by re-running
# this script.
#
# What it does:
#   1. `terraform output -raw tunnel_token` from the operator's TF
#      harness (containerised so the host's terraform version doesn't
#      matter). The CF API token is read from the harness's .secrets
#      file and passed via env to the container.
#   2. `kubectl create secret generic cloudflared-token -n techpulse`
#      against the caller's current kubectl context (must be pointed at
#      the alpha K3s cluster before running).
#
# Output is sensitive. The script never echoes or logs the token and
# pipes it straight into kubectl via stdin.

set -euo pipefail

HARNESS_DIR="${CLOUDFLARE_HARNESS_DIR:-$HOME/infra/techpulse-alpha-cloudflare}"
SECRETS_DIR="${HARNESS_DIR}/.secrets"
API_TOKEN_FILE="${SECRETS_DIR}/cf-api-token"
# Pre-merge of PR #119, the TF module source is the pr119-pages worktree.
# Post-merge, it's deploy/cloudflare/terraform on main. Expose the path
# so the caller can override if the module has moved.
MODULE_WORKTREE_MOUNT="${CLOUDFLARE_MODULE_WORKTREE:-$HOME/Documents/playground/tech-pulse/.claude/worktrees/pr119-pages}"
NAMESPACE="${NAMESPACE:-techpulse}"
SECRET_NAME="${SECRET_NAME:-cloudflared-token}"

if [[ ! -d "${HARNESS_DIR}" ]]; then
    echo "error: TF harness dir not found at ${HARNESS_DIR}" >&2
    echo "hint: set CLOUDFLARE_HARNESS_DIR to override" >&2
    exit 1
fi

if [[ ! -f "${API_TOKEN_FILE}" ]]; then
    echo "error: Cloudflare API token not found at ${API_TOKEN_FILE}" >&2
    echo "hint: the harness's .secrets dir should contain cf-api-token" >&2
    exit 1
fi

if ! command -v docker >/dev/null 2>&1; then
    echo "error: docker CLI not found on PATH" >&2
    exit 1
fi

if ! command -v kubectl >/dev/null 2>&1; then
    echo "error: kubectl CLI not found on PATH" >&2
    exit 1
fi

# Sanity-check the kubectl context before touching anything sensitive.
CTX=$(kubectl config current-context 2>/dev/null || true)
if [[ -z "${CTX}" ]]; then
    echo "error: no kubectl current-context" >&2
    exit 1
fi
echo "[bootstrap] using kubectl context: ${CTX}"
echo "[bootstrap] namespace: ${NAMESPACE}"
echo "[bootstrap] secret: ${SECRET_NAME}"

# Extract the tunnel token. The docker image runs as root by default,
# which is fine because the mounts are :ro where it matters.
echo "[bootstrap] extracting tunnel_token from Terraform state…"
TOKEN=$(
    docker run --rm \
        -e CLOUDFLARE_API_TOKEN="$(cat "${API_TOKEN_FILE}")" \
        -v "${HARNESS_DIR}:${HARNESS_DIR}" \
        -v "${MODULE_WORKTREE_MOUNT}:${MODULE_WORKTREE_MOUNT}:ro" \
        -w "${HARNESS_DIR}" \
        hashicorp/terraform:1.9 output -raw tunnel_token
)

if [[ -z "${TOKEN}" ]]; then
    echo "error: tunnel_token output was empty" >&2
    exit 1
fi

# Create (or replace) the Secret on alpha. The replace path uses
# server-side apply via `--dry-run=client -o yaml | kubectl apply -f -`
# so re-runs don't error on AlreadyExists.
echo "[bootstrap] writing Secret ${NAMESPACE}/${SECRET_NAME}…"
kubectl -n "${NAMESPACE}" create secret generic "${SECRET_NAME}" \
    --from-literal=token="${TOKEN}" \
    --dry-run=client -o yaml \
    | kubectl -n "${NAMESPACE}" apply -f - >/dev/null

echo "[bootstrap] done. cloudflared pods will pick up the new token on next rollout."

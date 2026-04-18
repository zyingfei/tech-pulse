#!/usr/bin/env bash
# Apply the K3s bootstrap manifests from the repository root.

set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

if ! command -v kubectl >/dev/null 2>&1; then
  echo "[error] kubectl is required to apply the K3s manifests." >&2
  exit 1
fi

echo "[deploy] applying K3s bootstrap manifests"
kubectl apply -k deploy/k3s

#!/usr/bin/env bash
# Apply the K3s bootstrap manifests from the repository root.

set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

if ! command -v kubectl >/dev/null 2>&1; then
  echo "[error] kubectl is required to apply the K3s manifests." >&2
  exit 1
fi

resolve_kubeconfig() {
  local candidate="${KUBECONFIG:-$HOME/.kube/config}"

  if [[ -r "$candidate" ]]; then
    export KUBECONFIG="$candidate"
    return 0
  fi

  if [[ -r /etc/rancher/k3s/k3s.yaml ]]; then
    export KUBECONFIG=/etc/rancher/k3s/k3s.yaml
    return 0
  fi

  return 1
}

if resolve_kubeconfig; then
  echo "[deploy] applying K3s bootstrap manifests with kubeconfig: ${KUBECONFIG}"
  kubectl apply -k deploy/k3s
elif [[ "${GITHUB_ACTIONS:-false}" == "true" ]]; then
  echo "[deploy] no kubeconfig found on GitHub Actions runner; validating K3s manifests with a client-side dry-run."
  kubectl apply -k deploy/k3s --dry-run=client
else
  echo "[error] No kubeconfig found for kubectl." >&2
  exit 1
fi

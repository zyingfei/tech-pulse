#!/usr/bin/env bash

set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
IMAGE_TAG="${FRONTEND_K3S_IMAGE:-techpulse/frontend:test-env}"

cd "$ROOT_DIR"

# Fallback to common docker paths if not in PATH (common on some self-hosted runners)
if ! command -v docker >/dev/null 2>&1; then
  for p in /usr/bin/docker /usr/local/bin/docker /snap/bin/docker; do
    if [[ -x "$p" ]]; then
      echo "[info] found docker at $p; adding to PATH"
      export PATH="$(dirname "$p"):$PATH"
      break
    fi
  done
fi

if ! command -v docker >/dev/null 2>&1; then
  echo "[error] docker is required to build the frontend image. Check PATH or installation." >&2
  exit 1
fi

DOCKER_CMD="docker"
if ! $DOCKER_CMD info >/dev/null 2>&1; then
  if sudo docker info >/dev/null 2>&1; then
    echo "[info] docker requires sudo; using sudo docker"
    DOCKER_CMD="sudo docker"
  else
    echo "[warning] docker is installed but both 'docker info' and 'sudo docker info' failed. Attempting with 'docker' anyway."
  fi
fi

echo "[build] frontend image -> ${IMAGE_TAG}"
$DOCKER_CMD build \
  -t "$IMAGE_TAG" \
  --build-arg VITE_GRAPHQL_ENDPOINT=/graphql \
  -f frontend/Dockerfile \
  .

IMAGE_TAR="$(mktemp -t techpulse-frontend-image.XXXXXX.tar)"
trap 'sudo rm -f "$IMAGE_TAR"' EXIT

$DOCKER_CMD save "$IMAGE_TAG" -o "$IMAGE_TAR"

if command -v k3s >/dev/null 2>&1; then
  echo "[load] importing frontend image into k3s via k3s ctr"
  sudo k3s ctr images import "$IMAGE_TAR"
elif command -v ctr >/dev/null 2>&1; then
  echo "[load] importing frontend image into k3s via ctr"
  sudo ctr -n k8s.io images import "$IMAGE_TAR"
else
  echo "[error] neither 'k3s' nor 'ctr' is available to import images into the cluster." >&2
  exit 1
fi

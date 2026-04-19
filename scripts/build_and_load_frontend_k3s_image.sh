#!/usr/bin/env bash

set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
IMAGE_TAG="${FRONTEND_K3S_IMAGE:-techpulse/frontend:test-env}"

cd "$ROOT_DIR"

if ! command -v docker >/dev/null 2>&1; then
  echo "[error] docker is required to build the frontend image." >&2
  exit 1
fi

echo "[build] frontend image -> ${IMAGE_TAG}"
docker build \
  -t "$IMAGE_TAG" \
  --build-arg VITE_GRAPHQL_ENDPOINT=/graphql \
  -f frontend/Dockerfile \
  .

IMAGE_TAR="$(mktemp -t techpulse-frontend-image.XXXXXX.tar)"
trap 'rm -f "$IMAGE_TAR"' EXIT

docker save "$IMAGE_TAG" -o "$IMAGE_TAR"

if command -v k3s >/dev/null 2>&1; then
  echo "[load] importing frontend image into k3s via k3s ctr"
  k3s ctr images import "$IMAGE_TAR"
elif command -v ctr >/dev/null 2>&1; then
  echo "[load] importing frontend image into k3s via ctr"
  ctr -n k8s.io images import "$IMAGE_TAR"
else
  echo "[error] neither 'k3s' nor 'ctr' is available to import images into the cluster." >&2
  exit 1
fi

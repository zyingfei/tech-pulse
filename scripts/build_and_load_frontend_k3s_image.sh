#!/usr/bin/env bash
# Build the frontend Docker image and import into K3s.
# Uses local registry cache (localhost:5000) to skip rebuild when
# Dockerfile + frontend source haven't changed.

set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

if ! command -v docker >/dev/null 2>&1; then
  for p in /usr/bin/docker /usr/local/bin/docker /snap/bin/docker; do
    [[ -x "$p" ]] && { export PATH="$(dirname "$p"):$PATH"; break; }
  done
fi

DOCKER_CMD="docker"
if ! $DOCKER_CMD info >/dev/null 2>&1; then
  if sudo docker info >/dev/null 2>&1; then
    DOCKER_CMD="sudo docker"
  else
    echo "[warning] docker info failed; attempting with 'docker' anyway" >&2
  fi
fi

REGISTRY="${LOCAL_REGISTRY:-localhost:5000}"
IMAGE_TAG="${FRONTEND_K3S_IMAGE:-techpulse/frontend:test-env}"
REG_LATEST="${REGISTRY}/techpulse/frontend:${FRONTEND_K3S_IMAGE_TAG:-test-env}"

content_hash() {
  git ls-files -- frontend/Dockerfile frontend \
    | sort | xargs sha256sum 2>/dev/null | sha256sum | cut -c1-12
}

registry_has() {
  local tag="$1"
  curl -fsS \
    -H "Accept: application/vnd.docker.distribution.manifest.v2+json" \
    "http://${REGISTRY}/v2/techpulse/frontend/manifests/${tag}" \
    >/dev/null 2>&1
}

HASH="$(content_hash)"
HASH_TAG="build-${HASH}"
IMAGE_TAR="$(mktemp -t techpulse-frontend.XXXXXX.tar)"
trap 'rm -f "$IMAGE_TAR"' EXIT

if registry_has "$HASH_TAG"; then
  echo "[frontend] cache hit (hash=${HASH}) — pulling from registry"
  # Force a clean pull: local image refs can outlive their layer blobs
  # after `docker system prune -af --volumes`, producing a manifest-only
  # tar on `docker save`. Wipe refs so pull re-fetches every layer.
  $DOCKER_CMD image rm -f "${REGISTRY}/techpulse/frontend:${HASH_TAG}" "$IMAGE_TAG" >/dev/null 2>&1 || true
  $DOCKER_CMD pull "${REGISTRY}/techpulse/frontend:${HASH_TAG}" >/dev/null
  $DOCKER_CMD tag  "${REGISTRY}/techpulse/frontend:${HASH_TAG}" "$IMAGE_TAG"
  $DOCKER_CMD save "$IMAGE_TAG" -o "$IMAGE_TAR"
  # Sanity: frontend image is ~20M. <2M means layers are missing — rebuild.
  tar_bytes="$(stat -c '%s' "$IMAGE_TAR" 2>/dev/null || stat -f '%z' "$IMAGE_TAR")"
  if [[ "${tar_bytes:-0}" -lt 2097152 ]]; then
    echo "[frontend] WARNING: cached image is only ${tar_bytes} bytes — rebuilding from source" >&2
    $DOCKER_CMD image rm -f "${REGISTRY}/techpulse/frontend:${HASH_TAG}" "$IMAGE_TAG" >/dev/null 2>&1 || true
    $DOCKER_CMD buildx build \
      --output "type=docker,dest=${IMAGE_TAR}" \
      --no-cache \
      --build-arg VITE_GRAPHQL_ENDPOINT=/graphql \
      -t "$IMAGE_TAG" \
      -f frontend/Dockerfile \
      .
    $DOCKER_CMD load -i "$IMAGE_TAR" >/dev/null
    $DOCKER_CMD tag "$IMAGE_TAG" "${REGISTRY}/techpulse/frontend:${HASH_TAG}"
    $DOCKER_CMD tag "$IMAGE_TAG" "$REG_LATEST"
    $DOCKER_CMD push "${REGISTRY}/techpulse/frontend:${HASH_TAG}" >/dev/null
    $DOCKER_CMD push "$REG_LATEST" >/dev/null
  fi
else
  echo "[frontend] building -> ${IMAGE_TAG} (hash=${HASH})"
  $DOCKER_CMD buildx build \
    --output "type=docker,dest=${IMAGE_TAR}" \
    --cache-from "type=registry,ref=${REGISTRY}/cache/techpulse-frontend" \
    --cache-to   "type=registry,ref=${REGISTRY}/cache/techpulse-frontend,mode=max" \
    --build-arg VITE_GRAPHQL_ENDPOINT=/graphql \
    -t "$IMAGE_TAG" \
    -f frontend/Dockerfile \
    .

  $DOCKER_CMD load -i "$IMAGE_TAR" >/dev/null
  $DOCKER_CMD tag "$IMAGE_TAG" "${REGISTRY}/techpulse/frontend:${HASH_TAG}"
  $DOCKER_CMD tag "$IMAGE_TAG" "$REG_LATEST"
  $DOCKER_CMD push "${REGISTRY}/techpulse/frontend:${HASH_TAG}" >/dev/null
  $DOCKER_CMD push "$REG_LATEST" >/dev/null
fi

echo "[frontend] importing into K3s ($(du -h "$IMAGE_TAR" | cut -f1))"

if command -v k3s >/dev/null 2>&1; then
  sudo k3s ctr images import "$IMAGE_TAR"
elif command -v ctr >/dev/null 2>&1; then
  sudo ctr -n k8s.io images import "$IMAGE_TAR"
else
  echo "[error] neither 'k3s' nor 'ctr' available" >&2
  exit 1
fi

echo "[done] frontend image loaded into K3s"

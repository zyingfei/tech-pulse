#!/usr/bin/env bash
# Build the pipeline Docker image and import into K3s.
# Uses local registry cache (localhost:5000) to skip rebuild when
# Dockerfile + pipeline source haven't changed.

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
  sudo docker info >/dev/null 2>&1 && DOCKER_CMD="sudo docker" || true
fi

REGISTRY="${LOCAL_REGISTRY:-localhost:5000}"
IMAGE_TAG="techpulse/pipeline:${PIPELINE_K3S_IMAGE_TAG:-test-env}"
REG_LATEST="${REGISTRY}/techpulse/pipeline:${PIPELINE_K3S_IMAGE_TAG:-test-env}"

# Content hash: everything that affects what ends up in the image.
# Keep this list in sync with what pipeline.Dockerfile actually COPYs.
# Notably includes:
#   - .dockerignore (controls what the build context includes — a change
#     that un-ignores data/seeds/ must trigger a rebuild even if no
#     pipeline/ file changed)
#   - deploy/pipeline.Dockerfile
#   - pipeline/ (all tracked source)
#   - data/seeds/ (YAMLs bundled at image build time)
#   - services/entity-catalog/src/main/resources/db/migration/ (Flyway
#     migrations copied in by the Dockerfile)
content_hash() {
  git ls-files -- \
    .dockerignore \
    deploy/pipeline.Dockerfile \
    pipeline \
    data/seeds \
    services/entity-catalog/src/main/resources/db/migration \
    | sort | xargs sha256sum 2>/dev/null | sha256sum | cut -c1-12
}

registry_has() {
  local tag="$1"
  curl -fsS \
    -H "Accept: application/vnd.docker.distribution.manifest.v2+json" \
    "http://${REGISTRY}/v2/techpulse/pipeline/manifests/${tag}" \
    >/dev/null 2>&1
}

HASH="$(content_hash)"
HASH_TAG="build-${HASH}"
IMAGE_TAR="$(mktemp -t techpulse-pipeline.XXXXXX.tar)"
trap 'rm -f "$IMAGE_TAR"' EXIT

if registry_has "$HASH_TAG"; then
  echo "[pipeline] cache hit (hash=${HASH}) — pulling from registry"
  # Force a clean pull: local image refs can outlive their layer blobs after
  # `docker system prune -af --volumes`, in which case `docker save` produces
  # a manifest-only tar (observed: 12K for pipeline, should be ~350M). Wipe
  # any local refs first so the pull re-fetches every layer from the registry.
  $DOCKER_CMD image rm -f "${REGISTRY}/techpulse/pipeline:${HASH_TAG}" "$IMAGE_TAG" >/dev/null 2>&1 || true
  $DOCKER_CMD pull "${REGISTRY}/techpulse/pipeline:${HASH_TAG}" >/dev/null
  $DOCKER_CMD tag  "${REGISTRY}/techpulse/pipeline:${HASH_TAG}" "$IMAGE_TAG"
  $DOCKER_CMD save "$IMAGE_TAG" -o "$IMAGE_TAR"
  # Sanity: pipeline image must be well over 1MB. Detect stale manifest refs.
  tar_bytes="$(stat -c '%s' "$IMAGE_TAR" 2>/dev/null || stat -f '%z' "$IMAGE_TAR")"
  if [[ "${tar_bytes:-0}" -lt 1048576 ]]; then
    echo "[pipeline] ERROR: cached image exported to ${tar_bytes} bytes — cache is corrupt, rebuilding from source" >&2
    $DOCKER_CMD image rm -f "${REGISTRY}/techpulse/pipeline:${HASH_TAG}" "$IMAGE_TAG" >/dev/null 2>&1 || true
    echo "[pipeline] building -> ${IMAGE_TAG} (hash=${HASH})"
    $DOCKER_CMD buildx build \
      --output "type=docker,dest=${IMAGE_TAR}" \
      --no-cache \
      -t "$IMAGE_TAG" \
      -f deploy/pipeline.Dockerfile .
    $DOCKER_CMD load -i "$IMAGE_TAR" >/dev/null
    $DOCKER_CMD tag "$IMAGE_TAG" "${REGISTRY}/techpulse/pipeline:${HASH_TAG}"
    $DOCKER_CMD tag "$IMAGE_TAG" "$REG_LATEST"
    $DOCKER_CMD push "${REGISTRY}/techpulse/pipeline:${HASH_TAG}" >/dev/null
    $DOCKER_CMD push "$REG_LATEST" >/dev/null
  fi
else
  echo "[pipeline] building -> ${IMAGE_TAG} (hash=${HASH})"
  $DOCKER_CMD buildx build \
    --output "type=docker,dest=${IMAGE_TAR}" \
    --cache-from "type=registry,ref=${REGISTRY}/cache/techpulse-pipeline" \
    --cache-to   "type=registry,ref=${REGISTRY}/cache/techpulse-pipeline,mode=max" \
    -t "$IMAGE_TAG" \
    -f deploy/pipeline.Dockerfile .

  $DOCKER_CMD load -i "$IMAGE_TAR" >/dev/null
  $DOCKER_CMD tag "$IMAGE_TAG" "${REGISTRY}/techpulse/pipeline:${HASH_TAG}"
  $DOCKER_CMD tag "$IMAGE_TAG" "$REG_LATEST"
  $DOCKER_CMD push "${REGISTRY}/techpulse/pipeline:${HASH_TAG}" >/dev/null
  $DOCKER_CMD push "$REG_LATEST" >/dev/null
fi

echo "[pipeline] importing into K3s ($(du -h "$IMAGE_TAR" | cut -f1))"

if command -v k3s >/dev/null 2>&1; then
  sudo k3s ctr images import "$IMAGE_TAR"
elif command -v ctr >/dev/null 2>&1; then
  sudo ctr -n k8s.io images import "$IMAGE_TAR"
else
  echo "[error] neither 'k3s' nor 'ctr' available" >&2
  exit 1
fi

echo "[done] pipeline image loaded into K3s"

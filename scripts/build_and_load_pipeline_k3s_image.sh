#!/usr/bin/env bash
# Build the pipeline Docker image and import into K3s.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

if ! command -v docker >/dev/null 2>&1; then
  for p in /usr/bin/docker /usr/local/bin/docker /snap/bin/docker; do
    [[ -x "$p" ]] && { export PATH="$(dirname "$p"):$PATH"; break; }
  done
fi

DOCKER_CMD="docker"
$DOCKER_CMD info >/dev/null 2>&1 || { sudo docker info >/dev/null 2>&1 && DOCKER_CMD="sudo docker"; }

IMAGE_TAG="techpulse/pipeline:${PIPELINE_K3S_IMAGE_TAG:-test-env}"
IMAGE_TAR="$(mktemp -t techpulse-pipeline.XXXXXX.tar)"
trap 'sudo rm -f "$IMAGE_TAR"' EXIT

# Use buildx to build AND export in one step.
# Docker 29 with containerd-snapshotter breaks `docker save` (produces
# empty tars), but `docker buildx build --output type=docker` works.
echo "[build] pipeline -> ${IMAGE_TAG}"
$DOCKER_CMD buildx build \
  --output "type=docker,dest=${IMAGE_TAR}" \
  -t "$IMAGE_TAG" \
  -f deploy/pipeline.Dockerfile .

echo "[save] tar size: $(du -h "$IMAGE_TAR" | cut -f1)"

# Import into K3s containerd
if command -v k3s >/dev/null 2>&1; then
  sudo k3s ctr images rm "docker.io/${IMAGE_TAG}" 2>/dev/null || true
  echo "[load] importing pipeline image into k3s via k3s ctr"
  sudo k3s ctr images import "$IMAGE_TAR"
elif command -v ctr >/dev/null 2>&1; then
  sudo ctr -n k8s.io images rm "docker.io/${IMAGE_TAG}" 2>/dev/null || true
  echo "[load] importing pipeline image into k3s via ctr"
  sudo ctr -n k8s.io images import "$IMAGE_TAR"
else
  echo "[error] neither 'k3s' nor 'ctr' available" >&2; exit 1
fi

echo "[done] pipeline image loaded into K3s"

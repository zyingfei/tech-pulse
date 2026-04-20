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

echo "[build] pipeline -> ${IMAGE_TAG}"
DOCKER_BUILDKIT=1 $DOCKER_CMD build -t "$IMAGE_TAG" -f deploy/pipeline.Dockerfile .

IMAGE_TAR="$(mktemp -t techpulse-pipeline.XXXXXX.tar)"
trap 'sudo rm -f "$IMAGE_TAR"' EXIT

echo "[save] exporting pipeline image to tar"
$DOCKER_CMD save "$IMAGE_TAG" -o "$IMAGE_TAR"

# Remove stale image tag from containerd to avoid content-store conflicts
# (ctr: content digest ... not found) on re-import.
if command -v k3s >/dev/null 2>&1; then
  sudo k3s ctr images rm "docker.io/${IMAGE_TAG}" 2>/dev/null || true
  echo "[load] importing pipeline image into k3s via k3s ctr"
  sudo k3s ctr images import --no-unpack "$IMAGE_TAR"
elif command -v ctr >/dev/null 2>&1; then
  sudo ctr -n k8s.io images rm "docker.io/${IMAGE_TAG}" 2>/dev/null || true
  echo "[load] importing pipeline image into k3s via ctr"
  sudo ctr -n k8s.io images import --no-unpack "$IMAGE_TAR"
else
  echo "[error] neither 'k3s' nor 'ctr' available" >&2; exit 1
fi

echo "[done] pipeline image loaded into K3s"

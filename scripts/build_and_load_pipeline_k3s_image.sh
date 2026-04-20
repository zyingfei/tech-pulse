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
$DOCKER_CMD build -t "$IMAGE_TAG" -f deploy/pipeline.Dockerfile .

IMAGE_TAR="$(mktemp -t techpulse-pipeline.XXXXXX.tar)"
trap 'sudo rm -f "$IMAGE_TAR"' EXIT

echo "[save] exporting pipeline image to tar"
$DOCKER_CMD save "$IMAGE_TAG" -o "$IMAGE_TAR"
echo "[save] tar size: $(du -h "$IMAGE_TAR" | cut -f1)"

# Import into K3s containerd.
# Work around "ctr: content digest ... not found" by removing stale
# image refs AND orphaned content blobs before import.
_import_k3s() {
  local ctr_cmd="$1"
  shift

  # Remove stale image tag
  $ctr_cmd images rm "docker.io/${IMAGE_TAG}" 2>/dev/null || true

  # Remove any stale python base-image references whose content may
  # have been garbage-collected (root cause of the digest error).
  $ctr_cmd images ls -q 2>/dev/null \
    | grep -i "python" \
    | xargs -r $ctr_cmd images rm 2>/dev/null || true

  echo "[load] importing pipeline image into k3s"
  if ! $ctr_cmd images import "$IMAGE_TAR" 2>&1; then
    echo "[warn] first import attempt failed — cleaning content store and retrying"
    # Extract layer digests from the tar manifest and remove stale content
    local digests
    digests="$(tar xf "$IMAGE_TAR" manifest.json -O 2>/dev/null \
      | python3 -c 'import json,sys; m=json.load(sys.stdin); [print(l.replace("/layer.tar","").replace("sha256:","sha256:")) for e in m for l in e.get("Layers",[])]' 2>/dev/null || true)"
    for d in $digests; do
      $ctr_cmd content rm "$d" 2>/dev/null || true
    done
    # Retry
    $ctr_cmd images import "$IMAGE_TAR"
  fi
}

if command -v k3s >/dev/null 2>&1; then
  _import_k3s "sudo k3s ctr"
elif command -v ctr >/dev/null 2>&1; then
  _import_k3s "sudo ctr -n k8s.io"
else
  echo "[error] neither 'k3s' nor 'ctr' available" >&2; exit 1
fi

echo "[done] pipeline image loaded into K3s"

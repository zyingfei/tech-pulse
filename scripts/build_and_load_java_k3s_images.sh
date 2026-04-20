#!/usr/bin/env bash
# Build Java service Docker images and import them into K3s.
# Mirrors the existing build_and_load_frontend_k3s_image.sh pattern.

set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

# Resolve docker command (same logic as frontend script)
if ! command -v docker >/dev/null 2>&1; then
  for p in /usr/bin/docker /usr/local/bin/docker /snap/bin/docker; do
    if [[ -x "$p" ]]; then
      export PATH="$(dirname "$p"):$PATH"
      break
    fi
  done
fi

DOCKER_CMD="docker"
if ! $DOCKER_CMD info >/dev/null 2>&1; then
  if sudo docker info >/dev/null 2>&1; then
    DOCKER_CMD="sudo docker"
  fi
fi

# Service definitions: name|gradle_task|service_dir
SERVICES=(
  "entity-catalog|:services:entity-catalog:bootJar|services/entity-catalog"
  "gateway|:services:gateway:bootJar|services/gateway"
  "trend-signal|:services:trend-signal:bootJar|services/trend-signal"
  "recommendation|:services:recommendation:bootJar|services/recommendation"
  "graph-adjacency|:services:graph-adjacency:bootJar|services/graph-adjacency"
  "insight|:services:insight:bootJar|services/insight"
  "streaming-signal|:services:streaming-signal:bootJar|services/streaming-signal"
  "admin-service|:services:admin-service:bootJar|services/admin-service"
)

IMAGE_TAG_SUFFIX="${JAVA_K3S_IMAGE_TAG:-test-env}"

for entry in "${SERVICES[@]}"; do
  IFS='|' read -r name gradle_task service_dir <<< "$entry"
  image_tag="techpulse/${name}:${IMAGE_TAG_SUFFIX}"

  echo "[build] ${name} -> ${image_tag}"
  $DOCKER_CMD build \
    -t "$image_tag" \
    --build-arg SERVICE_DIR="$service_dir" \
    --build-arg GRADLE_TASK="$gradle_task" \
    -f deploy/java-service.Dockerfile \
    .
done

# Export all images into a single tar and import into K3s
IMAGE_TAR="$(mktemp -t techpulse-java-images.XXXXXX.tar)"
trap 'sudo rm -f "$IMAGE_TAR"' EXIT

image_names=()
for entry in "${SERVICES[@]}"; do
  IFS='|' read -r name _ _ <<< "$entry"
  image_names+=("techpulse/${name}:${IMAGE_TAG_SUFFIX}")
done

echo "[save] exporting ${#image_names[@]} images to tar"
$DOCKER_CMD save "${image_names[@]}" -o "$IMAGE_TAR"

if command -v k3s >/dev/null 2>&1; then
  echo "[load] importing Java service images into k3s via k3s ctr"
  sudo k3s ctr images import "$IMAGE_TAR"
elif command -v ctr >/dev/null 2>&1; then
  echo "[load] importing Java service images into k3s via ctr"
  sudo ctr -n k8s.io images import "$IMAGE_TAR"
else
  echo "[error] neither 'k3s' nor 'ctr' is available to import images." >&2
  exit 1
fi

echo "[done] all Java service images loaded into K3s"

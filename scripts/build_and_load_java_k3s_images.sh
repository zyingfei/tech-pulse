#!/usr/bin/env bash
# Build Java service Docker images and import them into K3s.
# Uses docker buildx (BuildKit) so the Dockerfile's --mount=type=cache works,
# keeping ~/.gradle warm across builds (no Gradle wrapper re-download).

set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

# Resolve docker command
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
  image_tar="$(mktemp -t techpulse-${name}.XXXXXX.tar)"

  echo "[build] ${name} -> ${image_tag}"
  # buildx: enables BuildKit (--mount=type=cache) + avoids Docker 29 containerd issue
  $DOCKER_CMD buildx build \
    --output "type=docker,dest=${image_tar}" \
    --build-arg SERVICE_DIR="$service_dir" \
    --build-arg GRADLE_TASK="$gradle_task" \
    -f deploy/java-service.Dockerfile \
    -t "$image_tag" \
    .

  echo "[load] importing ${name} into K3s ($(du -h "$image_tar" | cut -f1))"
  if command -v k3s >/dev/null 2>&1; then
    sudo k3s ctr images import "$image_tar"
  elif command -v ctr >/dev/null 2>&1; then
    sudo ctr -n k8s.io images import "$image_tar"
  else
    echo "[error] neither 'k3s' nor 'ctr' available" >&2
    rm -f "$image_tar"
    exit 1
  fi
  rm -f "$image_tar"
done

echo "[done] all Java service images loaded into K3s"

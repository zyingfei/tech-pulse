#!/usr/bin/env bash
# Build Java service Docker images and import them into K3s.
#
# Optimizations:
#   1. Local registry cache (localhost:5000): if content hash matches a prior
#      build, skip the Docker build entirely and pull from the registry.
#   2. BuildKit --mount=type=cache for ~/.gradle: avoids Gradle re-downloads
#      on cache misses.
#   3. Parallel builds: all services build concurrently, serializing only on
#      the shared ~/.gradle BuildKit cache (sharing=locked).

set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

# --- Docker command resolution ---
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
IMAGE_TAG_SUFFIX="${JAVA_K3S_IMAGE_TAG:-test-env}"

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

# Compute a short content hash for a Java service image.
# Inputs: shared Dockerfile + gradle configs + service source tree (git-tracked).
compute_hash() {
  local service_dir="$1"
  # Use git to list tracked files so untracked/build output is excluded.
  git ls-files -- \
    deploy/java-service.Dockerfile \
    gradle/libs.versions.toml \
    build.gradle.kts settings.gradle.kts gradle.properties \
    gradlew gradle \
    proto techpulse-starter \
    "$service_dir" \
  | sort | xargs sha256sum 2>/dev/null | sha256sum | cut -c1-12
}

# Check if a tag exists in the local registry (no docker pull needed).
registry_has() {
  local name="$1" tag="$2"
  curl -fsS \
    -H "Accept: application/vnd.docker.distribution.manifest.v2+json" \
    "http://${REGISTRY}/v2/techpulse/${name}/manifests/${tag}" \
    >/dev/null 2>&1
}

# Build (or restore from cache) one service and import into K3s.
# Runs in a subshell so parallel invocations don't share state.
build_and_import() {
  local name="$1" gradle_task="$2" service_dir="$3"
  local local_tag="techpulse/${name}:${IMAGE_TAG_SUFFIX}"
  local reg_latest="${REGISTRY}/techpulse/${name}:${IMAGE_TAG_SUFFIX}"
  local image_tar
  image_tar="$(mktemp -t "techpulse-${name}.XXXXXX.tar")"

  local content_hash
  content_hash="$(compute_hash "$service_dir")"
  local hash_tag="build-${content_hash}"

  if registry_has "$name" "$hash_tag"; then
    # ── Cache hit: pull pre-built image, retag, export ──────────────────────
    echo "[${name}] cache hit (hash=${content_hash}) — pulling from registry"
    # Force a clean pull: local image refs can outlive their layer blobs
    # after `docker system prune -af --volumes`, producing a manifest-only
    # tar on `docker save`. Wipe refs so pull re-fetches every layer.
    $DOCKER_CMD image rm -f "${REGISTRY}/techpulse/${name}:${hash_tag}" "$local_tag" >/dev/null 2>&1 || true
    $DOCKER_CMD pull "${REGISTRY}/techpulse/${name}:${hash_tag}" >/dev/null
    $DOCKER_CMD tag  "${REGISTRY}/techpulse/${name}:${hash_tag}" "$local_tag"
    $DOCKER_CMD save "$local_tag" -o "$image_tar"
    # Sanity: Spring Boot images are 100M+. <10M means the cache lost its
    # layer blobs — bail out and rebuild rather than import a broken image.
    tar_bytes="$(stat -c '%s' "$image_tar" 2>/dev/null || stat -f '%z' "$image_tar")"
    if [[ "${tar_bytes:-0}" -lt 10485760 ]]; then
      echo "[${name}] WARNING: cached image is only ${tar_bytes} bytes — rebuilding from source" >&2
      $DOCKER_CMD image rm -f "${REGISTRY}/techpulse/${name}:${hash_tag}" "$local_tag" >/dev/null 2>&1 || true
      $DOCKER_CMD buildx build \
        --output "type=docker,dest=${image_tar}" \
        --no-cache \
        --build-arg SERVICE_DIR="$service_dir" \
        --build-arg GRADLE_TASK="$gradle_task" \
        -f deploy/java-service.Dockerfile \
        -t "$local_tag" \
        .
      $DOCKER_CMD load -i "$image_tar" >/dev/null
      $DOCKER_CMD tag "$local_tag" "${REGISTRY}/techpulse/${name}:${hash_tag}"
      $DOCKER_CMD tag "$local_tag" "$reg_latest"
      $DOCKER_CMD push "${REGISTRY}/techpulse/${name}:${hash_tag}" >/dev/null
      $DOCKER_CMD push "$reg_latest" >/dev/null
    fi
  else
    # ── Cache miss: build with BuildKit registry cache ───────────────────────
    echo "[${name}] building -> ${local_tag} (hash=${content_hash})"
    $DOCKER_CMD buildx build \
      --output "type=docker,dest=${image_tar}" \
      --cache-from "type=registry,ref=${REGISTRY}/cache/techpulse-${name}" \
      --cache-to   "type=registry,ref=${REGISTRY}/cache/techpulse-${name},mode=max" \
      --build-arg SERVICE_DIR="$service_dir" \
      --build-arg GRADLE_TASK="$gradle_task" \
      -f deploy/java-service.Dockerfile \
      -t "$local_tag" \
      .

    # Push to registry with content-hash tag (skip-cache key) + rolling tag
    $DOCKER_CMD load -i "$image_tar" >/dev/null
    $DOCKER_CMD tag "$local_tag" "${REGISTRY}/techpulse/${name}:${hash_tag}"
    $DOCKER_CMD tag "$local_tag" "$reg_latest"
    $DOCKER_CMD push "${REGISTRY}/techpulse/${name}:${hash_tag}" >/dev/null
    $DOCKER_CMD push "$reg_latest" >/dev/null
  fi

  local size
  size="$(du -h "$image_tar" | cut -f1)"
  echo "[${name}] importing into K3s (${size})"

  if command -v k3s >/dev/null 2>&1; then
    sudo k3s ctr images import "$image_tar"
  elif command -v ctr >/dev/null 2>&1; then
    sudo ctr -n k8s.io images import "$image_tar"
  else
    echo "[error] neither 'k3s' nor 'ctr' available" >&2
    rm -f "$image_tar"
    return 1
  fi

  rm -f "$image_tar"
  echo "[${name}] done"
}

export -f build_and_import compute_hash registry_has
export DOCKER_CMD REGISTRY IMAGE_TAG_SUFFIX

# ── Launch all builds in parallel ───────────────────────────────────────────
declare -a pids=()
declare -a names=()

for entry in "${SERVICES[@]}"; do
  IFS='|' read -r name gradle_task service_dir <<< "$entry"
  build_and_import "$name" "$gradle_task" "$service_dir" &
  pids+=($!)
  names+=("$name")
done

# ── Collect results ──────────────────────────────────────────────────────────
failed=0
for i in "${!pids[@]}"; do
  if ! wait "${pids[$i]}"; then
    echo "[error] ${names[$i]} failed" >&2
    failed=$((failed + 1))
  fi
done

if [ "$failed" -gt 0 ]; then
  echo "[error] ${failed} service(s) failed to build/import" >&2
  exit 1
fi

echo "[done] all Java service images loaded into K3s"

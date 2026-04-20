#!/usr/bin/env bash
# Start a local Docker registry at localhost:5000 (idempotent).
# Used as a build cache: images are pushed here after build and pulled on cache hit,
# avoiding full rebuilds when Dockerfile + sources haven't changed.

set -euo pipefail

REGISTRY_NAME="${LOCAL_REGISTRY_NAME:-techpulse-registry}"
REGISTRY_PORT="${LOCAL_REGISTRY_PORT:-5000}"

# Resolve docker command
DOCKER_CMD="docker"
if ! command -v docker >/dev/null 2>&1; then
  for p in /usr/bin/docker /usr/local/bin/docker /snap/bin/docker; do
    [[ -x "$p" ]] && { export PATH="$(dirname "$p"):$PATH"; break; }
  done
fi
if ! $DOCKER_CMD info >/dev/null 2>&1; then
  sudo docker info >/dev/null 2>&1 && DOCKER_CMD="sudo docker" || true
fi
export DOCKER_CMD

already_running() {
  $DOCKER_CMD inspect --format '{{.State.Running}}' "$REGISTRY_NAME" 2>/dev/null | grep -q true
}

if already_running; then
  echo "[registry] already running at localhost:${REGISTRY_PORT}"
  exit 0
fi

if $DOCKER_CMD inspect "$REGISTRY_NAME" >/dev/null 2>&1; then
  # Container exists but stopped — start it
  echo "[registry] starting stopped container ${REGISTRY_NAME}"
  $DOCKER_CMD start "$REGISTRY_NAME" >/dev/null
else
  echo "[registry] creating and starting registry at localhost:${REGISTRY_PORT}"
  $DOCKER_CMD run -d \
    --name "$REGISTRY_NAME" \
    --restart unless-stopped \
    -p "${REGISTRY_PORT}:5000" \
    -v techpulse-registry-data:/var/lib/registry \
    registry:2
fi

# Wait up to 10s for registry to become ready
for i in $(seq 1 10); do
  if curl -fsS "http://localhost:${REGISTRY_PORT}/v2/" >/dev/null 2>&1; then
    echo "[registry] ready at localhost:${REGISTRY_PORT}"
    exit 0
  fi
  sleep 1
done
echo "[registry] warning: registry may not be ready yet" >&2

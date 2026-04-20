#!/usr/bin/env bash

set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

if [[ -f .env ]]; then
  # shellcheck disable=SC1091
  set -a
  source ./.env
  set +a
fi

require() {
  if ! command -v "$1" >/dev/null 2>&1; then
    echo "smoke_compose.sh: missing required command: $1" >&2
    exit 1
  fi
}

require docker
docker compose version >/dev/null 2>&1 || {
  echo "smoke_compose.sh: docker compose plugin is not available" >&2
  exit 1
}
require make
require curl
require python3

TEST_ENV_HOST="${TEST_ENV_HOST:-localhost}"
TEST_ENV_USER="${TEST_ENV_USER:-ubuntu}"

docker_compose=(docker compose)
smoke_host="$TEST_ENV_HOST"
if [[ "$TEST_ENV_HOST" != "localhost" && "$TEST_ENV_HOST" != "127.0.0.1" ]]; then
  docker_compose=(env DOCKER_HOST="ssh://${TEST_ENV_USER}@${TEST_ENV_HOST}" docker compose)
fi

infra_compose=("${docker_compose[@]}" -f deploy/docker-compose.infra.yml)
dev_compose=("${docker_compose[@]}" -f deploy/docker-compose.infra.yml -f deploy/docker-compose.yml)

service_base_url="http://${smoke_host}"

"${infra_compose[@]}" config >/dev/null
"${dev_compose[@]}" config >/dev/null

teardown_existing_stack() {
  "${dev_compose[@]}" down -v >/dev/null 2>&1 || true
  "${infra_compose[@]}" down -v >/dev/null 2>&1 || true
}

cleanup() {
  if [[ "${SMOKE_KEEP_RUNNING:-0}" == "1" ]]; then
    return
  fi

  teardown_existing_stack
}

trap cleanup EXIT INT TERM

build_services() {
  local -a services=(
    entity-catalog
    gateway
    trend-signal
    recommendation
    graph-adjacency
    insight
    streaming-signal
  )

  for service in "${services[@]}"; do
    echo "Building ${service}..."
    "${dev_compose[@]}" build "$service"
  done
}

wait_for_health() {
  local service="$1"
  local timeout_seconds="${2:-600}"
  shift 2
  local -a compose_cmd=("$@")
  local start_epoch
  start_epoch="$(date +%s)"

  while true; do
    local container_id
    container_id="$("${compose_cmd[@]}" ps -q "$service" 2>/dev/null || true)"
    if [[ -n "$container_id" ]]; then
      local health_status
      health_status="$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "$container_id" 2>/dev/null || true)"
      if [[ "$health_status" == "healthy" || "$health_status" == "running" ]]; then
        return 0
      fi
    fi

    if (( "$(date +%s)" - start_epoch > timeout_seconds )); then
      echo "Timed out waiting for $service" >&2
      "${compose_cmd[@]}" ps >&2 || true
      "${compose_cmd[@]}" logs --no-color --tail=200 "$service" >&2 || true
      exit 1
    fi

    sleep 5
  done
}

echo "Tearing down any existing compose stack..."
teardown_existing_stack

echo "Building services sequentially..."
build_services

echo "Starting compose stack..."
"${dev_compose[@]}" up -d --no-build

wait_for_health postgres 600 "${infra_compose[@]}"
wait_for_health redis 600 "${infra_compose[@]}"
wait_for_health redpanda 600 "${infra_compose[@]}"
wait_for_health meilisearch 600 "${infra_compose[@]}"
wait_for_health prometheus 600 "${infra_compose[@]}"
wait_for_health grafana 600 "${infra_compose[@]}"

wait_for_health gateway 600 "${dev_compose[@]}"
wait_for_health entity-catalog 600 "${dev_compose[@]}"
wait_for_health trend-signal 600 "${dev_compose[@]}"
wait_for_health recommendation 600 "${dev_compose[@]}"
wait_for_health graph-adjacency 600 "${dev_compose[@]}"
wait_for_health insight 600 "${dev_compose[@]}"
wait_for_health streaming-signal 600 "${dev_compose[@]}"

wait_for_prometheus_targets() {
  local timeout_seconds="${1:-180}"
  local start_epoch
  start_epoch="$(date +%s)"

  while true; do
    local prometheus_targets
    if ! prometheus_targets="$(
      curl -fsS "${service_base_url}:9090/api/v1/query?query=up"
    )"; then
      prometheus_targets=""
    fi

    if python3 - "$prometheus_targets" <<'PY'
import json
import sys

payload = json.loads(sys.argv[1])
if payload.get("status") != "success":
    raise SystemExit(payload)

expected_jobs = {
    "gateway",
    "entity-catalog",
    "trend-signal",
    "recommendation",
    "graph-adjacency",
    "insight",
    "streaming-signal",
}

seen = {}
for item in payload["data"]["result"]:
    labels = item["metric"]
    job = labels.get("job")
    if job in expected_jobs:
        seen[job] = item["value"][1]

missing = expected_jobs - seen.keys()
down = {job for job, value in seen.items() if value != "1"}
if missing or down:
    print(f"missing={sorted(missing)} down={sorted(down)}", file=sys.stderr)
    raise SystemExit(1)
PY
    then
      return 0
    fi

    if (( "$(date +%s)" - start_epoch > timeout_seconds )); then
      echo "Timed out waiting for Prometheus targets to report up=1" >&2
      curl -fsS "${service_base_url}:9090/api/v1/query?query=up" >&2 || true
      exit 1
    fi

    sleep 5
  done
}

graphql_health_response="$(
  curl -fsS \
    -H 'Content-Type: application/json' \
    -d '{"query":"query { healthCheck }"}' \
    "${service_base_url}:8080/graphql"
)"

graphql_health_value="$(
  python3 - "$graphql_health_response" <<'PY'
import json
import sys

payload = json.loads(sys.argv[1])
if payload.get("errors"):
    raise SystemExit(payload["errors"])
print(payload["data"]["healthCheck"])
PY
)"

if [[ "$graphql_health_value" != "UP" ]]; then
  echo "Expected GraphQL healthCheck to return UP, got: $graphql_health_value" >&2
  exit 1
fi

graphql_search_response="$(
  curl -fsS \
    -H 'Content-Type: application/json' \
    -d '{"query":"query { searchTechnologies(query: \"kubernetes\") { totalCount items { technology { canonicalName aliases maturity } } } }"}' \
    "${service_base_url}:8080/graphql"
)"

python3 - "$graphql_search_response" <<'PY'
import json
import sys

payload = json.loads(sys.argv[1])
if payload.get("errors"):
    raise SystemExit(payload["errors"])

search = payload["data"]["searchTechnologies"]
assert search["totalCount"] == 1, search
assert len(search["items"]) == 1, search
tech = search["items"][0]["technology"]
assert tech["canonicalName"] == "Kubernetes", tech
assert tech["aliases"] == ["k8s"], tech
assert tech["maturity"] == "mature", tech
PY

wait_for_prometheus_targets 180

echo "Compose smoke checks passed."

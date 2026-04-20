#!/usr/bin/env bash
# TechPulse Pipeline CLI — trigger, status, logs via admin-service API.
set -euo pipefail

ADMIN_URL="${TECHPULSE_ADMIN_URL:-http://${TEST_ENV_HOST:-localhost}:30087/internal/admin}"

usage() {
  cat <<EOF
Usage:
  $(basename "$0") trigger [--preset smoke|homelab_small|homelab_full] [--notes "..."]
  $(basename "$0") status <run-id>
  $(basename "$0") latest
  $(basename "$0") logs [run-id] [--tail N]

Environment:
  TECHPULSE_ADMIN_URL   Admin service base URL (default: http://\${TEST_ENV_HOST}:30087/internal/admin)
  TEST_ENV_HOST         K3s host (default: localhost)
EOF
  exit 1
}

require_jq() {
  command -v jq >/dev/null 2>&1 || { echo "Error: jq is required but not installed." >&2; exit 1; }
}

cmd_trigger() {
  local preset="" notes=""
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --preset) preset="$2"; shift 2 ;;
      --notes)  notes="$2"; shift 2 ;;
      *) echo "Unknown option: $1" >&2; usage ;;
    esac
  done

  local body='{}'
  if [[ -n "$preset" ]]; then
    body=$(jq -n --arg p "$preset" '{preset: $p}')
  fi
  if [[ -n "$notes" ]]; then
    body=$(echo "$body" | jq --arg n "$notes" '. + {notes: $n}')
  fi

  echo "[trigger] POST ${ADMIN_URL}/pipeline/trigger"
  curl -fsS -X POST \
    -H 'Content-Type: application/json' \
    -d "$body" \
    "${ADMIN_URL}/pipeline/trigger" | jq .
}

cmd_status() {
  local run_id="${1:?Usage: $(basename "$0") status <run-id>}"
  curl -fsS "${ADMIN_URL}/pipeline/runs/${run_id}" | jq .
}

cmd_latest() {
  curl -fsS "${ADMIN_URL}/pipeline/runs/latest" | jq .
}

cmd_logs() {
  local run_id="" tail_lines=100
  while [[ $# -gt 0 ]]; do
    case "$1" in
      --tail) tail_lines="$2"; shift 2 ;;
      *)
        if [[ -z "$run_id" ]]; then
          run_id="$1"; shift
        else
          echo "Unknown option: $1" >&2; usage
        fi
        ;;
    esac
  done

  # If no run-id provided, get the latest run's job name and use kubectl
  if [[ -z "$run_id" ]]; then
    local job_name
    job_name=$(curl -fsS "${ADMIN_URL}/pipeline/runs/latest" | jq -r '.jobName // empty')
    if [[ -z "$job_name" ]]; then
      echo "No pipeline runs found." >&2; exit 1
    fi
    echo "[logs] kubectl logs for job/${job_name}"
    kubectl -n techpulse logs "job/${job_name}" --tail="${tail_lines}" 2>/dev/null || \
      echo "Could not get logs via kubectl. Trying API fallback..."
    return
  fi

  # Use kubectl with the job name from the run
  local job_name
  job_name=$(curl -fsS "${ADMIN_URL}/pipeline/runs/${run_id}" | jq -r '.jobName // empty')
  if [[ -z "$job_name" ]]; then
    echo "No job associated with run: ${run_id}" >&2; exit 1
  fi
  echo "[logs] kubectl logs for job/${job_name}"
  kubectl -n techpulse logs "job/${job_name}" --tail="${tail_lines}"
}

[[ $# -lt 1 ]] && usage
require_jq

cmd="$1"; shift
case "$cmd" in
  trigger) cmd_trigger "$@" ;;
  status)  cmd_status "$@" ;;
  latest)  cmd_latest ;;
  logs)    cmd_logs "$@" ;;
  *)       echo "Unknown command: $cmd" >&2; usage ;;
esac

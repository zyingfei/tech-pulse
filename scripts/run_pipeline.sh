#!/usr/bin/env bash
# Run the batch ETL pipeline with a consistent local or runner environment.

set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

if ! command -v uv >/dev/null 2>&1; then
  echo "[error] uv is required to run the batch pipeline." >&2
  exit 1
fi

mkdir -p data

# Cache discipline: use the shared host-level cache when available so that
# manual SSH runs, runner jobs, and K8s pipeline Jobs all share one tree —
# downloads happen strictly once per source.  Fall back to $HOME/.cache for
# developer workstations where /var/cache/techpulse does not exist.
DEFAULT_SHARED_CACHE="/var/cache/techpulse"
if [[ -z "${TECHPULSE_CACHE_ROOT:-}" ]]; then
  if [[ -d "$DEFAULT_SHARED_CACHE" && -w "$DEFAULT_SHARED_CACHE" ]]; then
    TECHPULSE_CACHE_ROOT="$DEFAULT_SHARED_CACHE"
  else
    TECHPULSE_CACHE_ROOT="${HOME}/.cache/techpulse"
  fi
fi
: "${UV_CACHE_DIR:=${HOME}/.cache/uv}"
: "${HF_HOME:=${TECHPULSE_CACHE_ROOT}/huggingface}"
: "${HF_DATASETS_CACHE:=${HF_HOME}/datasets}"
: "${HF_HUB_CACHE:=${HF_HOME}/hub}"
export TECHPULSE_CACHE_ROOT UV_CACHE_DIR HF_HOME HF_DATASETS_CACHE HF_HUB_CACHE
mkdir -p "$TECHPULSE_CACHE_ROOT" "$UV_CACHE_DIR" "$HF_DATASETS_CACHE" "$HF_HUB_CACHE"

echo "[cache] TECHPULSE_CACHE_ROOT=${TECHPULSE_CACHE_ROOT}"
echo "[cache] UV_CACHE_DIR=${UV_CACHE_DIR}"
echo "[cache] HF_HOME=${HF_HOME}"

echo "[pipeline] starting TechPulse batch ingestion via Prefect"
cd pipeline
uv run python src/prefect_pipeline.py

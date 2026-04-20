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

# Keep runtime and data caches outside the checkout so the self-hosted runner can reuse them.
: "${TECHPULSE_CACHE_ROOT:=${HOME}/.cache/techpulse}"
: "${UV_CACHE_DIR:=${HOME}/.cache/uv}"
: "${HF_HOME:=${HOME}/.cache/huggingface}"
: "${HF_DATASETS_CACHE:=${HF_HOME}/datasets}"
: "${HF_HUB_CACHE:=${HF_HOME}/hub}"
export TECHPULSE_CACHE_ROOT UV_CACHE_DIR HF_HOME HF_DATASETS_CACHE HF_HUB_CACHE
mkdir -p "$TECHPULSE_CACHE_ROOT" "$UV_CACHE_DIR" "$HF_DATASETS_CACHE" "$HF_HUB_CACHE"

echo "[cache] TECHPULSE_CACHE_ROOT=${TECHPULSE_CACHE_ROOT}"
echo "[cache] UV_CACHE_DIR=${UV_CACHE_DIR}"
echo "[cache] HF_HOME=${HF_HOME}"

echo "[pipeline] starting TechPulse batch ingestion via Prefect"
uv run \
  --with prefect \
  --with polars \
  --with duckdb \
  --with rapidfuzz \
  --with splink \
  --with requests \
  --with datasets \
  --with pyarrow \
  --with meilisearch \
  --with psycopg2-binary \
  --with networkx \
  --with scipy \
  pipeline/src/prefect_pipeline.py

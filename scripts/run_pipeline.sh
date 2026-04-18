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

run_requests_ingest() {
  local script="$1"
  echo "[run] ${script}"
  uv run --with polars --with requests --with pyarrow "$script"
}

run_datasets_ingest() {
  local script="$1"
  echo "[run] ${script}"
  uv run --with polars --with datasets --with pyarrow "$script"
}

echo "[pipeline] starting TechPulse batch ingestion"

OUTPUT_PATH="data/tech_entities_wikidata.parquet" run_requests_ingest pipeline/src/ingest_wikidata.py
OUTPUT_PATH="data/survey_signals.parquet" run_requests_ingest pipeline/src/ingest_so.py
OUTPUT_PATH="data/package_metadata.parquet" run_requests_ingest pipeline/src/ingest_deps.py

if [[ "${PIPELINE_SKIP_GH_ARCHIVE:-0}" == "1" ]]; then
  echo "[skip] PIPELINE_SKIP_GH_ARCHIVE=1; skipping GH Archive ingest."
else
  OUTPUT_PATH="data/gh_archive_events.parquet" MAX_EVENTS="${PIPELINE_GH_ARCHIVE_MAX_EVENTS:-20000}" run_requests_ingest pipeline/src/ingest_gh_archive.py
fi

if [[ "${PIPELINE_SKIP_HF:-0}" == "1" ]]; then
  echo "[skip] PIPELINE_SKIP_HF=1; skipping HuggingFace-backed ingests."
elif [[ -n "${HF_TOKEN:-}" ]]; then
  OUTPUT_PATH="data/technologies.parquet" MAX_ROWS="${PIPELINE_GITHUB_MAX_ROWS:-500000}" run_datasets_ingest pipeline/src/ingest_github.py
  OUTPUT_PATH="data/discussion_signals.parquet" MAX_ROWS="${PIPELINE_HN_MAX_ROWS:-100000}" run_datasets_ingest pipeline/src/ingest_hn.py
else
  echo "[skip] HF_TOKEN is not set; skipping HuggingFace-backed ingests."
fi

echo "[pipeline] complete"

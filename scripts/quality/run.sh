#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SUITE=""
ARGS=()

while [[ $# -gt 0 ]]; do
  case "$1" in
    --suite)
      SUITE="${2:-}"
      shift 2
      ;;
    --suite=*)
      SUITE="${1#--suite=}"
      shift
      ;;
    *)
      ARGS+=("$1")
      shift
      ;;
  esac
done

if [[ -z "${SUITE}" ]]; then
  echo "usage: scripts/quality/run.sh --suite <catalog_gates|index_gates> [suite args]" >&2
  exit 2
fi

run_pipeline_python() {
  cd "${ROOT_DIR}/pipeline"
  if [[ -n "${QUALITY_PYTHON:-}" ]]; then
    exec "${QUALITY_PYTHON}" "$@"
  fi
  exec uv run python "$@"
}

case "${SUITE}" in
  catalog_gates)
    run_pipeline_python src/quality/catalog_gates.py catalog "${ARGS[@]}"
    ;;
  index_gates)
    exec "${ROOT_DIR}/scripts/quality/index_gates.sh" "${ARGS[@]}"
    ;;
  *)
    echo "unknown quality suite: ${SUITE}" >&2
    exit 2
    ;;
esac

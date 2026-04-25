#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"

cd "${ROOT_DIR}/pipeline"
if [[ -n "${QUALITY_PYTHON:-}" ]]; then
  exec "${QUALITY_PYTHON}" src/quality/catalog_gates.py index "$@"
fi

exec uv run python src/quality/catalog_gates.py index "$@"

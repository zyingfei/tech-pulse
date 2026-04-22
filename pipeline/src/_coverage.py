"""Per-source coverage JSON for the ingest pipeline.

Each ingest step writes ``data/coverage/<source>.json`` on success capturing how
many rows landed and what observed-at range they span.  A final ``CoverageGate``
stage aggregates these files and fails the pipeline run if any *required*
source is missing its file or reports ``rows_ingested == 0``.

Start as file-based observability (not a DB table) — promote to a table if we
need historical trending.  Each pipeline run either overwrites per-source files
or (when ``reset_coverage`` is called at the prelude) starts with an empty dir.
"""

from __future__ import annotations

import json
import shutil
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path
from typing import Iterable

ROOT_DIR = Path(__file__).resolve().parents[2]
DATA_DIR = ROOT_DIR / "data"

_SUMMARY_FILENAME = "_summary.json"


class CoverageGateError(RuntimeError):
    """Raised when a required source is missing or empty at gate time."""


def _resolve_dir(coverage_dir: Path | None) -> Path:
    return Path(coverage_dir) if coverage_dir is not None else DATA_DIR / "coverage"


def _encode_ts(ts: datetime | None) -> str | None:
    """ISO-8601 with ``Z`` for UTC; ``None`` → ``None`` (emitted as JSON null).

    ``datetime.isoformat`` gives ``+00:00``; we normalise to ``Z`` for
    readability but ``summarize_coverage`` accepts either.
    """
    if ts is None:
        return None
    if ts.tzinfo is None:
        ts = ts.replace(tzinfo=timezone.utc)
    else:
        ts = ts.astimezone(timezone.utc)
    return ts.isoformat().replace("+00:00", "Z")


def write_coverage(
    source: str,
    run_id: str | None,
    rows_ingested: int,
    entities_covered: int | None,
    observed_at_min: datetime | None,
    observed_at_max: datetime | None,
    coverage_dir: Path | None = None,
) -> Path:
    """Write ``data/coverage/<source>.json`` capturing this ingest step's stats.

    ``coverage_dir`` defaults to ``DATA_DIR / 'coverage'`` where ``DATA_DIR`` is
    the project ``data/`` directory resolved relative to this module.
    Repeated calls for the same source overwrite the file.
    """
    directory = _resolve_dir(coverage_dir)
    directory.mkdir(parents=True, exist_ok=True)

    payload = {
        "source": source,
        "run_id": run_id,
        "rows_ingested": int(rows_ingested),
        "entities_covered": (
            int(entities_covered) if entities_covered is not None else None
        ),
        "observed_at_min": _encode_ts(observed_at_min),
        "observed_at_max": _encode_ts(observed_at_max),
        "available_at": datetime.now(timezone.utc).isoformat().replace(
            "+00:00", "Z"
        ),
    }

    path = directory / f"{source}.json"
    with open(path, "w") as f:
        json.dump(payload, f, indent=2)
    return path


def _iter_source_files(directory: Path) -> Iterable[Path]:
    if not directory.exists():
        return []
    return sorted(
        p for p in directory.glob("*.json") if p.name != _SUMMARY_FILENAME
    )


def summarize_coverage(coverage_dir: Path | None = None) -> dict:
    """Read ``data/coverage/*.json`` (except ``_summary.json``) and return an
    aggregate dict with one entry per source.  Also writes
    ``data/coverage/_summary.json`` with the same payload."""
    directory = _resolve_dir(coverage_dir)

    sources: dict[str, dict] = {}
    for path in _iter_source_files(directory):
        try:
            with open(path) as f:
                data = json.load(f)
        except (OSError, json.JSONDecodeError) as e:
            sources[path.stem] = {"error": f"failed to read: {e}"}
            continue
        # Key the aggregate by the declared source name so a mis-renamed file
        # doesn't silently hide a record.
        key = data.get("source") or path.stem
        sources[key] = data

    summary = {
        "generated_at": datetime.now(timezone.utc).isoformat().replace(
            "+00:00", "Z"
        ),
        "sources": sources,
    }

    if directory.exists():
        with open(directory / _SUMMARY_FILENAME, "w") as f:
            json.dump(summary, f, indent=2)

    return summary


def assert_required_sources(
    required: list[str], coverage_dir: Path | None = None
) -> None:
    """Raise ``CoverageGateError`` if any ``required`` source is missing its
    coverage file OR reports ``rows_ingested == 0``."""
    if not required:
        return

    directory = _resolve_dir(coverage_dir)
    errors: list[str] = []

    for source in required:
        path = directory / f"{source}.json"
        if not path.exists():
            errors.append(f"missing coverage file for required source '{source}'")
            continue
        try:
            with open(path) as f:
                data = json.load(f)
        except (OSError, json.JSONDecodeError) as e:
            errors.append(f"could not read coverage for '{source}': {e}")
            continue
        rows = data.get("rows_ingested")
        if not isinstance(rows, int) or rows <= 0:
            errors.append(
                f"required source '{source}' reports rows_ingested={rows!r}"
            )

    if errors:
        joined = "; ".join(errors)
        raise CoverageGateError(
            f"Coverage gate failed ({len(errors)} issue(s)): {joined}"
        )


def reset_coverage(coverage_dir: Path | None = None) -> None:
    """Remove the coverage directory so a fresh run starts clean.

    Safe if the directory doesn't exist yet.  Used as a prelude in the
    pipeline so orphaned per-source files from deleted sources don't leak
    into the final summary.
    """
    directory = _resolve_dir(coverage_dir)
    if directory.exists():
        shutil.rmtree(directory)

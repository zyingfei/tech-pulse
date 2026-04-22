#!/usr/bin/env python3
"""Final-stage gate that reads per-source coverage JSON and fails the pipeline
run if any required source is missing or reports zero rows.

Required sources default to ``hn`` + ``hn_mentions`` — the narrow slice that
matters for shadow-ranker output today.  The list can be widened via
``PIPELINE_REQUIRED_SOURCES=hn,hn_mentions,gh_archive``.

For dev / smoke profiles that skip the HN path, set
``PIPELINE_REQUIRED_SOURCES=`` (empty) and the gate passes trivially.
"""

from __future__ import annotations

import json
import os
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from _coverage import (  # noqa: E402
    CoverageGateError,
    assert_required_sources,
    summarize_coverage,
)


DEFAULT_REQUIRED = ("hn", "hn_mentions")


def _parse_required(raw: str | None) -> list[str]:
    """Parse ``PIPELINE_REQUIRED_SOURCES``.

    Unset → the defaults; empty string → no required sources (smoke profile
    convention); non-empty → comma-separated list.
    """
    if raw is None:
        return list(DEFAULT_REQUIRED)
    stripped = raw.strip()
    if not stripped:
        return []
    return [s.strip() for s in stripped.split(",") if s.strip()]


def _log_summary(summary: dict) -> None:
    """Print a single JSON line so pipeline logs carry the aggregate."""
    print("[coverage_gate] summary:", json.dumps(summary, indent=2))


def main() -> int:
    required = _parse_required(os.getenv("PIPELINE_REQUIRED_SOURCES"))
    profile = os.getenv("TECHPULSE_CORPUS_PROFILE")

    # Smoke runs skip HN entirely; don't gate on sources that won't exist.
    if profile == "smoke" and os.getenv("PIPELINE_REQUIRED_SOURCES") is None:
        print(
            "[coverage_gate] smoke profile detected — clearing default "
            "required sources; set PIPELINE_REQUIRED_SOURCES explicitly to "
            "override."
        )
        required = []

    summary = summarize_coverage()
    _log_summary(summary)

    print(f"[coverage_gate] required sources: {required or '(none)'}")
    try:
        assert_required_sources(required)
    except CoverageGateError as e:
        print(f"[coverage_gate] FAIL: {e}", file=sys.stderr)
        return 1
    print("[coverage_gate] OK — all required sources present and non-empty.")
    return 0


if __name__ == "__main__":
    sys.exit(main())

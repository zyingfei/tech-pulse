#!/usr/bin/env python3
"""Phantom-entity cleanup — set technology.suppressed_at on stop-phrase matches.

Non-destructive: this script never DELETEs. It sets a TIMESTAMPTZ so the
suppression is fully reversible (run `UPDATE technology SET suppressed_at =
NULL WHERE id = ...` to un-suppress). Two phases:

1. **Dry-run (default)** — emits the match set to
   ``data/cleanup/<YYYYMMDD>_phantom_candidates.csv`` and prints a summary.
   Does not touch the database.
2. **--confirm** — wraps the UPDATE in a single transaction. Refuses to run
   unless a dry-run CSV for the same day already exists (forces a review
   cycle; operator must inspect the CSV and then re-run with --confirm).

Stop-phrase definitions come from ``data/seeds/entity_stop_phrases.yaml``,
which carries both literal ``stop_phrases`` and regex ``stop_regex`` lists.
Matching is case-insensitive and runs against ``canonical_name``.

Environment:
  TECHPULSE_CLEANUP_DSN   — optional psycopg2 DSN override; otherwise
                            derived from DB_HOST/DB_PORT/DB_NAME/DB_USER/
                            DB_PASSWORD so it matches load_postgres.py.
"""

from __future__ import annotations

import argparse
import csv
import os
import re
import sys
from datetime import datetime
from pathlib import Path
from typing import Iterable

import yaml

ROOT_DIR = Path(__file__).resolve().parents[2]
DATA_DIR = ROOT_DIR / "data"
# Seeds live OUTSIDE /app/data in the pipeline container because that
# path is PVC-mounted at runtime and shadows image-baked files. Prefer
# the env-var path (set to /app/seeds in the Dockerfile) and fall
# through to data/seeds/ for local dev outside containers.
SEEDS_DIR = Path(os.getenv("TECHPULSE_SEEDS_DIR") or (DATA_DIR / "seeds"))
DEFAULT_STOP_PATH = SEEDS_DIR / "entity_stop_phrases.yaml"
DEFAULT_OUTPUT_DIR = DATA_DIR / "cleanup"


def load_stop_phrases(path: Path) -> tuple[list[str], list[re.Pattern[str]]]:
    """Read stop_phrases (literal) and stop_regex (compiled) from YAML."""
    if not path.exists():
        raise FileNotFoundError(f"stop-phrase file missing: {path}")
    with open(path) as f:
        doc = yaml.safe_load(f) or {}
    literals = [str(p).strip().lower() for p in (doc.get("stop_phrases") or []) if p]
    regexes: list[re.Pattern[str]] = []
    for pat in doc.get("stop_regex") or []:
        if not pat:
            continue
        try:
            regexes.append(re.compile(pat, re.IGNORECASE))
        except re.error as exc:
            print(f"[cleanup] WARNING: invalid regex {pat!r}: {exc}", file=sys.stderr)
    return literals, regexes


def matches_stop(name: str, literals: Iterable[str], regexes: Iterable[re.Pattern[str]]) -> bool:
    """True when the canonical_name matches any literal or regex stop rule.

    Literal matches are substring + exact case-insensitive with a
    normalization pass that treats hyphens and underscores as spaces.
    This is critical because resolve_entities writes canonical_name
    as a slug (`structural-query`) while the YAML uses human-readable
    form (`structural query`) — without normalization, the match misses.
    Regex matches run with IGNORECASE against the raw name (unaltered).
    """
    if not name:
        return False
    lower = name.strip().lower()
    if not lower:
        return False
    # Normalized form for literal comparison: hyphens + underscores → spaces,
    # collapse repeated whitespace.
    normalized = re.sub(r"\s+", " ", lower.replace("-", " ").replace("_", " "))
    for phrase in literals:
        if not phrase:
            continue
        phrase_norm = re.sub(r"\s+", " ", phrase.replace("-", " ").replace("_", " "))
        if (
            lower == phrase or phrase in lower
            or normalized == phrase_norm or phrase_norm in normalized
        ):
            return True
    for pattern in regexes:
        if pattern.search(name):
            return True
    return False


def find_matches(
    rows: Iterable[tuple[str, str]],
    literals: Iterable[str],
    regexes: Iterable[re.Pattern[str]],
) -> list[tuple[str, str]]:
    """Return (id, canonical_name) tuples whose name matches a stop rule."""
    matched: list[tuple[str, str]] = []
    for tech_id, canonical_name in rows:
        if matches_stop(canonical_name, literals, regexes):
            matched.append((tech_id, canonical_name))
    return matched


def dry_run_csv_path(output_dir: Path, today: str) -> Path:
    return output_dir / f"{today}_phantom_candidates.csv"


def write_dry_run(matches: list[tuple[str, str]], output_dir: Path, today: str) -> Path:
    output_dir.mkdir(parents=True, exist_ok=True)
    path = dry_run_csv_path(output_dir, today)
    with open(path, "w", newline="", encoding="utf-8") as fh:
        writer = csv.writer(fh)
        writer.writerow(["id", "canonical_name"])
        for tech_id, name in matches:
            writer.writerow([tech_id, name])
    return path


def _load_rows_from_db(dsn: str | None) -> list[tuple[str, str]]:
    """Stream every un-suppressed technology row. Deferred import so the
    test suite doesn't require psycopg2 to import this module.
    """
    import psycopg2  # local import — optional runtime dep

    conn = psycopg2.connect(dsn) if dsn else psycopg2.connect(_default_dsn())
    try:
        with conn.cursor() as cur:
            cur.execute(
                "SELECT id, canonical_name FROM technology WHERE suppressed_at IS NULL"
            )
            return [(r[0], r[1] or "") for r in cur.fetchall()]
    finally:
        conn.close()


def _apply_suppression(dsn: str | None, ids: list[str]) -> int:
    """UPDATE technology SET suppressed_at = now() for the given IDs, in one tx."""
    if not ids:
        return 0
    import psycopg2  # local import — optional runtime dep

    conn = psycopg2.connect(dsn) if dsn else psycopg2.connect(_default_dsn())
    try:
        with conn:
            with conn.cursor() as cur:
                cur.execute(
                    "UPDATE technology SET suppressed_at = now() WHERE id = ANY(%s) AND suppressed_at IS NULL",
                    (ids,),
                )
                return cur.rowcount
    finally:
        conn.close()


def _default_dsn() -> str:
    # Prefer DATABASE_URL — every other pipeline script reads this, and
    # prefect_pipeline passes it in env_overrides. Fall through to
    # piece-wise DB_* env vars for local-dev convenience.
    db_url = os.getenv("DATABASE_URL")
    if db_url:
        return db_url
    host = os.getenv("DB_HOST", "localhost")
    port = os.getenv("DB_PORT", "5432")
    name = os.getenv("DB_NAME", "techpulse")
    user = os.getenv("DB_USER", "techpulse")
    password = os.getenv("DB_PASSWORD", "techpulse")
    return f"host={host} port={port} dbname={name} user={user} password={password}"


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--stop-phrases",
        type=Path,
        default=DEFAULT_STOP_PATH,
        help="Path to entity_stop_phrases.yaml",
    )
    parser.add_argument(
        "--output-dir",
        type=Path,
        default=DEFAULT_OUTPUT_DIR,
        help="Directory for dry-run CSVs",
    )
    parser.add_argument(
        "--confirm",
        action="store_true",
        help="Apply the UPDATE after a dry-run CSV has been produced",
    )
    parser.add_argument(
        "--dsn",
        default=os.getenv("TECHPULSE_CLEANUP_DSN"),
        help="psycopg2 DSN; defaults to DB_* env vars",
    )
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv)
    literals, regexes = load_stop_phrases(args.stop_phrases)
    today = datetime.now().strftime("%Y%m%d")

    if not args.confirm:
        rows = _load_rows_from_db(args.dsn)
        matches = find_matches(rows, literals, regexes)
        csv_path = write_dry_run(matches, args.output_dir, today)
        print(f"[cleanup] dry-run: {len(matches)} match(es) -> {csv_path}")
        print("[cleanup] rerun with --confirm to apply suppression")
        return 0

    csv_path = dry_run_csv_path(args.output_dir, today)
    if not csv_path.exists():
        print(
            f"[cleanup] refusing --confirm: no dry-run CSV at {csv_path}."
            " Run without --confirm first.",
            file=sys.stderr,
        )
        return 1

    # Re-compute from the DB rather than reading the CSV so a stale CSV
    # doesn't cause us to suppress entities that have been un-suppressed
    # since the dry-run.
    rows = _load_rows_from_db(args.dsn)
    matches = find_matches(rows, literals, regexes)
    ids = [m[0] for m in matches]
    rowcount = _apply_suppression(args.dsn, ids)
    print(f"[cleanup] suppression applied: {rowcount} row(s)")
    return 0


if __name__ == "__main__":
    sys.exit(main())

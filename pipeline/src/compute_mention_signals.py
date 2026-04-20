#!/usr/bin/env python3
"""Compute per-tech weekly mention signals from HN and GH Archive data.

Reads:
  - data/discussion_signals.parquet  (HN posts: id, title, score, timestamp, date)
  - data/gh_archive_events.parquet   (GH events: repo_name, type, timestamp)
  - data/entity_snapshot.parquet     (resolved entities: entity_id, display_name, aliases)

Writes to Postgres trend_metric table:
  (tech_id, metric_type, value, timestamp)
  metric_type: 'hn_mentions' | 'gh_events'

This is idempotent — uses ON CONFLICT DO UPDATE.
"""

import os
import re
import sys
from collections import defaultdict
from pathlib import Path

import polars as pl
import psycopg2
from psycopg2.extras import execute_values

ROOT_DIR = Path(__file__).resolve().parents[2]
DATA_DIR = ROOT_DIR / "data"

# Minimum name length to avoid false positives (e.g. "go", "c", "r")
MIN_NAME_LENGTH = 3

CASE_SENSITIVE_NAMES = {
    "go", "rust", "swift", "dart", "ruby", "julia", "scala",
    "spring", "flask", "express", "next", "vue", "react",
    "kafka", "redis", "docker", "ansible", "terraform",
    "helm", "nginx", "git",
}


def _build_entity_patterns(
    snapshot_path: Path,
) -> tuple[re.Pattern | None, re.Pattern | None, dict[str, str]]:
    """Build combined alternation patterns for O(1) per-title entity detection."""
    df = pl.read_parquet(snapshot_path)
    name_to_eid: dict[str, str] = {}
    for row in df.iter_rows(named=True):
        eid = row["entity_id"]
        for name in [row.get("display_name", ""), row.get("canonical_name", "")]:
            if name and len(name) >= MIN_NAME_LENGTH:
                name_to_eid.setdefault(name.lower(), eid)
        for alias in (row.get("aliases") or []):
            if alias and len(alias) >= MIN_NAME_LENGTH:
                name_to_eid.setdefault(alias.lower(), eid)

    cs_names = sorted(
        (n for n in name_to_eid if n in CASE_SENSITIVE_NAMES), key=len, reverse=True
    )
    ci_names = sorted(
        (n for n in name_to_eid if n not in CASE_SENSITIVE_NAMES), key=len, reverse=True
    )
    cs_pat = (
        re.compile(r"\b(" + "|".join(re.escape(n) for n in cs_names) + r")\b")
        if cs_names else None
    )
    ci_pat = (
        re.compile(
            r"\b(" + "|".join(re.escape(n) for n in ci_names) + r")\b", re.IGNORECASE
        )
        if ci_names else None
    )
    return cs_pat, ci_pat, name_to_eid


def _find_entities_in_text(
    text: str,
    cs_pat: re.Pattern | None,
    ci_pat: re.Pattern | None,
    name_to_eid: dict[str, str],
) -> set[str]:
    found: set[str] = set()
    if cs_pat:
        for m in cs_pat.finditer(text):
            eid = name_to_eid.get(m.group(0).lower())
            if eid:
                found.add(eid)
    if ci_pat:
        for m in ci_pat.finditer(text):
            eid = name_to_eid.get(m.group(0).lower())
            if eid:
                found.add(eid)
    return found


def compute_hn_signals(
    discussion_path: Path,
    cs_pat: re.Pattern | None,
    ci_pat: re.Pattern | None,
    name_to_eid: dict[str, str],
) -> dict[tuple[str, str], float]:
    """Return {(entity_id, week_ts): mention_count}."""
    if not discussion_path.exists():
        print("[signals] discussion_signals.parquet not found — skipping HN signals")
        return {}

    df = pl.read_parquet(discussion_path)
    if "title" not in df.columns or "timestamp" not in df.columns:
        print("[signals] unexpected schema in discussion_signals.parquet — skipping")
        return {}

    ts_col = pl.col("timestamp")
    if df.schema["timestamp"] in (pl.Int64, pl.Int32, pl.UInt32, pl.UInt64):
        ts_col = pl.from_epoch(ts_col, time_unit="s")
    df = df.with_columns(ts_col.dt.truncate("1w").alias("week"))

    counts: dict[tuple[str, str], float] = defaultdict(float)
    for row in df.iter_rows(named=True):
        title = row.get("title") or ""
        week = row.get("week")
        if not title or week is None:
            continue
        for eid in _find_entities_in_text(title, cs_pat, ci_pat, name_to_eid):
            counts[(eid, str(week))] += 1.0

    print(f"[signals] HN: {len(counts)} (entity, week) mention pairs from {len(df)} posts")
    return dict(counts)


def compute_gh_signals(
    gh_archive_path: Path,
    cs_pat: re.Pattern | None,
    ci_pat: re.Pattern | None,
    name_to_eid: dict[str, str],
) -> dict[tuple[str, str], float]:
    """Return {(entity_id, week_ts): event_count} from GH Archive repo names."""
    if not gh_archive_path.exists():
        print("[signals] gh_archive_events.parquet not found — skipping GH signals")
        return {}

    df = pl.read_parquet(gh_archive_path)
    if "repo_name" not in df.columns or "timestamp" not in df.columns:
        print("[signals] unexpected schema in gh_archive_events.parquet — skipping")
        return {}

    ts_col = pl.col("timestamp")
    if df.schema["timestamp"] in (pl.Int64, pl.Int32, pl.UInt32, pl.UInt64):
        ts_col = pl.from_epoch(ts_col, time_unit="s")
    df = df.with_columns(ts_col.dt.truncate("1w").alias("week"))

    counts: dict[tuple[str, str], float] = defaultdict(float)
    for row in df.iter_rows(named=True):
        repo_name = (row.get("repo_name") or "").split("/")[-1]
        week = row.get("week")
        if not repo_name or week is None:
            continue
        for eid in _find_entities_in_text(repo_name, cs_pat, ci_pat, name_to_eid):
            counts[(eid, str(week))] += 1.0

    print(f"[signals] GH Archive: {len(counts)} (entity, week) event pairs from {len(df)} events")
    return dict(counts)


def upsert_trend_metrics(
    conn,
    hn_signals: dict[tuple[str, str], float],
    gh_signals: dict[tuple[str, str], float],
) -> int:
    rows: list[tuple] = []
    for (eid, week), count in hn_signals.items():
        rows.append((eid, "hn_mentions", count, week))
    for (eid, week), count in gh_signals.items():
        rows.append((eid, "gh_events", count, week))

    if not rows:
        print("[signals] no trend metric rows to upsert")
        return 0

    with conn.cursor() as cur:
        execute_values(
            cur,
            """
            INSERT INTO trend_metric (tech_id, metric_type, value, timestamp)
            VALUES %s
            ON CONFLICT (tech_id, metric_type, timestamp)
            DO UPDATE SET value = EXCLUDED.value
            """,
            rows,
        )
    conn.commit()
    print(f"[signals] upserted {len(rows)} rows into trend_metric")
    return len(rows)


def main() -> int:
    db_url = os.getenv("DATABASE_URL", "postgresql://techpulse:techpulse@localhost:5432/techpulse")

    snapshot_path = DATA_DIR / "entity_snapshot.parquet"
    discussion_path = DATA_DIR / "discussion_signals.parquet"
    gh_archive_path = DATA_DIR / "gh_archive_events.parquet"

    if not snapshot_path.exists():
        print(f"[signals] ERROR: entity_snapshot.parquet not found at {snapshot_path}", file=sys.stderr)
        return 1

    print("[signals] building entity match patterns...")
    cs_pat, ci_pat, name_to_eid = _build_entity_patterns(snapshot_path)
    print(f"[signals] {len(name_to_eid)} entity names → 2 combined alternation patterns")

    hn_signals = compute_hn_signals(discussion_path, cs_pat, ci_pat, name_to_eid)
    gh_signals = compute_gh_signals(gh_archive_path, cs_pat, ci_pat, name_to_eid)

    if not hn_signals and not gh_signals:
        print("[signals] no signals computed — trend_metric will remain empty")
        return 0

    try:
        conn = psycopg2.connect(db_url)
        total = upsert_trend_metrics(conn, hn_signals, gh_signals)
        conn.close()
        print(f"[signals] done. {total} trend_metric rows written.")
    except Exception as e:
        print(f"[signals] ERROR: {e}", file=sys.stderr)
        return 1

    return 0


if __name__ == "__main__":
    sys.exit(main())

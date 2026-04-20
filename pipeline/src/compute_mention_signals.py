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
from pathlib import Path

import polars as pl
import psycopg2
from psycopg2.extras import execute_values

ROOT_DIR = Path(__file__).resolve().parents[2]
DATA_DIR = ROOT_DIR / "data"

MIN_NAME_LENGTH = 3

CASE_SENSITIVE_NAMES = {
    "go", "rust", "swift", "dart", "ruby", "julia", "scala",
    "spring", "flask", "express", "next", "vue", "react",
    "kafka", "redis", "docker", "ansible", "terraform",
    "helm", "nginx", "git",
}


def _build_lookup(snapshot_path: Path) -> tuple[str | None, str | None, pl.DataFrame]:
    """Return (cs_pattern, ci_pattern, name_eid_df) for vectorized matching."""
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

    cs_names = sorted((n for n in name_to_eid if n in CASE_SENSITIVE_NAMES), key=len, reverse=True)
    ci_names = sorted((n for n in name_to_eid if n not in CASE_SENSITIVE_NAMES), key=len, reverse=True)

    cs_pat = r"\b(" + "|".join(re.escape(n) for n in cs_names) + r")\b" if cs_names else None
    ci_pat = r"(?i)\b(" + "|".join(re.escape(n) for n in ci_names) + r")\b" if ci_names else None

    name_eid_df = pl.DataFrame(
        {"name_lower": list(name_to_eid.keys()), "entity_id": list(name_to_eid.values())}
    )
    return cs_pat, ci_pat, name_eid_df


def _count_signals(
    df: pl.DataFrame,
    text_col: str,
    cs_pat: str | None,
    ci_pat: str | None,
    name_eid_df: pl.DataFrame,
) -> pl.DataFrame:
    """Vectorized: extract_all → explode → join → group_by week+entity → count.

    Returns DataFrame with columns: entity_id, week, count
    """
    ts_col = pl.col("timestamp")
    if df.schema["timestamp"] in (pl.Int64, pl.Int32, pl.UInt32, pl.UInt64):
        ts_col = pl.from_epoch(ts_col, time_unit="s")
    df = df.with_columns(ts_col.dt.truncate("1w").alias("week"))

    text = df[text_col].fill_null("")

    def _extract(pattern: str) -> pl.DataFrame:
        return (
            df.select([pl.col("week"), pl.col(text_col).fill_null("").str.extract_all(pattern).alias("matches")])
            .explode("matches")
            .filter(pl.col("matches").is_not_null())
            .with_columns(pl.col("matches").str.to_lowercase().alias("name_lower"))
            .join(name_eid_df, on="name_lower", how="inner")
            .group_by(["entity_id", "week"])
            .agg(pl.len().alias("count"))
        )

    frames = []
    if cs_pat:
        frames.append(_extract(cs_pat))
    if ci_pat:
        frames.append(_extract(ci_pat))

    if not frames:
        return pl.DataFrame({"entity_id": [], "week": [], "count": []})

    # Merge counts from both passes
    result = frames[0]
    for other in frames[1:]:
        result = (
            pl.concat([result, other])
            .group_by(["entity_id", "week"])
            .agg(pl.col("count").sum())
        )
    return result


def compute_hn_signals(
    discussion_path: Path,
    cs_pat: str | None,
    ci_pat: str | None,
    name_eid_df: pl.DataFrame,
) -> dict[tuple[str, str], float]:
    if not discussion_path.exists():
        print("[signals] discussion_signals.parquet not found — skipping HN signals")
        return {}

    df = pl.read_parquet(discussion_path)
    if "title" not in df.columns or "timestamp" not in df.columns:
        print("[signals] unexpected schema in discussion_signals.parquet — skipping")
        return {}

    result = _count_signals(df, "title", cs_pat, ci_pat, name_eid_df)
    counts = {(row["entity_id"], str(row["week"])): float(row["count"]) for row in result.iter_rows(named=True)}
    print(f"[signals] HN: {len(counts)} (entity, week) mention pairs from {len(df)} posts")
    return counts


def compute_gh_signals(
    gh_archive_path: Path,
    cs_pat: str | None,
    ci_pat: str | None,
    name_eid_df: pl.DataFrame,
) -> dict[tuple[str, str], float]:
    if not gh_archive_path.exists():
        print("[signals] gh_archive_events.parquet not found — skipping GH signals")
        return {}

    df = pl.read_parquet(gh_archive_path)
    if "repo_name" not in df.columns or "timestamp" not in df.columns:
        print("[signals] unexpected schema in gh_archive_events.parquet — skipping")
        return {}

    # Strip org prefix from repo_name before matching
    df = df.with_columns(
        pl.col("repo_name").str.split("/").list.last().alias("repo_name")
    )

    result = _count_signals(df, "repo_name", cs_pat, ci_pat, name_eid_df)
    counts = {(row["entity_id"], str(row["week"])): float(row["count"]) for row in result.iter_rows(named=True)}
    print(f"[signals] GH Archive: {len(counts)} (entity, week) event pairs from {len(df)} events")
    return counts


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

    print("[signals] building entity lookup...")
    cs_pat, ci_pat, name_eid_df = _build_lookup(snapshot_path)
    print(f"[signals] {len(name_eid_df)} entity names → vectorized alternation patterns")

    hn_signals = compute_hn_signals(discussion_path, cs_pat, ci_pat, name_eid_df)
    gh_signals = compute_gh_signals(gh_archive_path, cs_pat, ci_pat, name_eid_df)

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

#!/usr/bin/env python3
"""
Offline trend feature computation for TechPulse.

Reads time-series signals from the trend_metric table, computes statistical
features (Z-scores, linear regression slopes), and upserts results into
trend_summary.

Features computed (contribute to growth_score, momentum_score, breakout_score):
  growth_score    - Z-score of recent signal value vs. the entity's own history
  momentum_score  - Normalized slope of a linear regression over the window
  breakout_score  - Probability-like score that recent growth is a statistical outlier

When trend_metric is empty (seed / local dev), the job falls back to computing
scores from quality_score alone so that trend_summary always has non-null values.

Usage:
  python compute_trend_features.py [--snapshot-ver VERSION] [--window-days N] [--db-url URL]
"""

from __future__ import annotations

import argparse
import os
import sys
from datetime import datetime, timedelta, timezone
from pathlib import Path

import polars as pl
import psycopg2
from psycopg2.extras import execute_values

ROOT_DIR = Path(__file__).resolve().parents[2]
DEFAULT_DB_URL = os.getenv("DATABASE_URL", "postgresql://techpulse:techpulse@localhost:5432/techpulse")
FEATURES_DIR = ROOT_DIR / "data" / "features"

# Lookback window for slope/z-score calculation
DEFAULT_WINDOW_DAYS = 90


def load_trend_metrics(conn, window_days: int) -> pl.DataFrame:
    """Load recent trend_metric rows within the lookback window."""
    cutoff = datetime.now(timezone.utc) - timedelta(days=window_days)
    with conn.cursor() as cur:
        cur.execute(
            """
            SELECT tech_id, metric_type, value, timestamp
            FROM trend_metric
            WHERE timestamp >= %s
            ORDER BY tech_id, metric_type, timestamp
            """,
            (cutoff,),
        )
        rows = cur.fetchall()

    if not rows:
        return pl.DataFrame(
            schema={
                "tech_id": pl.Utf8,
                "metric_type": pl.Utf8,
                "value": pl.Float64,
                "timestamp": pl.Datetime,
            }
        )

    return pl.DataFrame(
        {
            "tech_id": [r[0] for r in rows],
            "metric_type": [r[1] for r in rows],
            "value": [float(r[2]) for r in rows],
            "timestamp": [r[3] for r in rows],
        }
    )


def load_quality_scores(conn) -> dict[str, float]:
    """Load quality_score from technology as a fallback signal."""
    with conn.cursor() as cur:
        cur.execute("SELECT id, COALESCE(quality_score, 0.0) FROM technology")
        return {row[0]: float(row[1]) for row in cur.fetchall()}


def _safe_slope(xs: list[float], ys: list[float]) -> float:
    """Compute the slope of a linear regression, returning 0 on degenerate input."""
    n = len(xs)
    if n < 2:
        return 0.0
    mean_x = sum(xs) / n
    mean_y = sum(ys) / n
    num = sum((x - mean_x) * (y - mean_y) for x, y in zip(xs, ys))
    den = sum((x - mean_x) ** 2 for x in xs)
    return num / den if den > 1e-12 else 0.0


def _safe_zscore_last(values: list[float]) -> float:
    """Z-score of the last value relative to the series, clamped to [-3, 3]."""
    if len(values) < 2:
        return 0.0
    mean = sum(values) / len(values)
    variance = sum((v - mean) ** 2 for v in values) / len(values)
    std = variance ** 0.5
    if std < 1e-12:
        return 0.0
    z = (values[-1] - mean) / std
    return max(-3.0, min(3.0, z))


def compute_from_metrics(df: pl.DataFrame) -> dict[str, dict[str, float]]:
    """
    For each tech_id, compute growth, momentum, and breakout scores
    from the time-series data in trend_metric.

    Returns: tech_id → {growth_score, momentum_score, breakout_score}
    """
    results: dict[str, dict[str, float]] = {}

    tech_ids = df["tech_id"].unique().to_list()
    for tech_id in tech_ids:
        tech_df = df.filter(pl.col("tech_id") == tech_id)
        # Aggregate across metric types: sum values per day.
        daily = (
            tech_df.with_columns(pl.col("timestamp").dt.date().alias("date"))
            .group_by("date")
            .agg(pl.col("value").sum().alias("agg_value"))
            .sort("date")
        )
        values = daily["agg_value"].to_list()
        xs = list(range(len(values)))

        slope = _safe_slope(xs, values)
        z = _safe_zscore_last(values)

        # Normalize slope to [0, 1]: sigmoid-like squashing.
        import math

        momentum = 1.0 / (1.0 + math.exp(-10.0 * slope))  # [0, 1]
        growth = max(0.0, min(1.0, (z + 3.0) / 6.0))       # rescale [-3,3] → [0,1]
        breakout = max(0.0, min(1.0, (z - 1.5) / 1.5)) if z > 1.5 else 0.0

        results[tech_id] = {
            "growth_score": growth,
            "momentum_score": momentum,
            "breakout_score": breakout,
        }

    return results


def compute_from_quality(quality_scores: dict[str, float]) -> dict[str, dict[str, float]]:
    """
    Fallback when trend_metric is empty: derive scores from quality_score.

    quality_score is already [0, 1]; momentum and breakout are set conservatively.
    """
    results: dict[str, dict[str, float]] = {}
    for tech_id, qs in quality_scores.items():
        results[tech_id] = {
            "growth_score": qs * 0.8,
            "momentum_score": qs * 0.6,
            "breakout_score": max(0.0, (qs - 0.7) * 3.3),  # non-zero only for high quality
        }
    return results


def merge_scores(
    metric_scores: dict[str, dict[str, float]],
    quality_scores: dict[str, float],
) -> pl.DataFrame:
    """
    Merge metric-derived and quality-fallback scores.
    Entities with metric data use computed scores;
    entities without metric data fall back to quality-derived scores.
    """
    all_ids = set(quality_scores.keys()) | set(metric_scores.keys())
    fallback = compute_from_quality(quality_scores)

    rows = []
    for tech_id in sorted(all_ids):
        scores = metric_scores.get(tech_id) or fallback.get(tech_id) or {}
        rows.append(
            {
                "tech_id": tech_id,
                "growth_score": float(scores.get("growth_score", 0.0)),
                "momentum_score": float(scores.get("momentum_score", 0.0)),
                "breakout_score": float(scores.get("breakout_score", 0.0)),
            }
        )

    return pl.DataFrame(rows)


def write_parquet(df: pl.DataFrame, snapshot_ver: str) -> Path:
    """Persist trend features to a versioned Parquet file."""
    FEATURES_DIR.mkdir(parents=True, exist_ok=True)
    out_path = FEATURES_DIR / f"trend_features_{snapshot_ver}.parquet"
    df.write_parquet(out_path)
    print(f"[trend] wrote {len(df)} rows → {out_path}")
    return out_path


def upsert_trend_summary(conn, df: pl.DataFrame) -> None:
    """Upsert computed trend scores into trend_summary."""
    records = [
        (
            row["tech_id"],
            row["growth_score"],
            row["momentum_score"],
            row["breakout_score"],
            datetime.now(timezone.utc),
        )
        for row in df.to_dicts()
    ]

    with conn.cursor() as cur:
        execute_values(
            cur,
            """
            INSERT INTO trend_summary (tech_id, growth_score, momentum_score, breakout_score, last_updated)
            VALUES %s
            ON CONFLICT (tech_id)
            DO UPDATE SET
                growth_score    = EXCLUDED.growth_score,
                momentum_score  = EXCLUDED.momentum_score,
                breakout_score  = EXCLUDED.breakout_score,
                last_updated    = EXCLUDED.last_updated
            """,
            records,
        )
    conn.commit()
    print(f"[trend] upserted {len(records)} rows into trend_summary")


def resolve_active_feature_set(conn) -> str:
    with conn.cursor() as cur:
        cur.execute(
            "SELECT feature_set_version FROM active_feature_set ORDER BY updated_at DESC LIMIT 1"
        )
        row = cur.fetchone()
    if not row:
        raise RuntimeError("No active_feature_set configured.")
    return row[0]


def register_feature_snapshot(
    conn, snapshot_ver: str, feature_set_ver: str, snapshot_url: str
) -> None:
    with conn.cursor() as cur:
        cur.execute(
            """
            INSERT INTO feature_snapshot (version, feature_set_version, snapshot_url)
            VALUES (%s, %s, %s)
            ON CONFLICT (version) DO UPDATE
                SET snapshot_url = EXCLUDED.snapshot_url
            """,
            (snapshot_ver, feature_set_ver, snapshot_url),
        )
    conn.commit()
    print(f"[trend] registered feature_snapshot version={snapshot_ver}")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Compute offline trend features")
    parser.add_argument("--snapshot-ver", default=None)
    parser.add_argument("--window-days", type=int, default=DEFAULT_WINDOW_DAYS)
    parser.add_argument("--db-url", default=DEFAULT_DB_URL)
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args(argv)

    snapshot_ver = args.snapshot_ver or f"trend-{datetime.now(timezone.utc).strftime('%Y%m%dT%H%M%SZ')}"

    print(f"[trend] connecting to {args.db_url.split('@')[-1]} ...")
    conn = psycopg2.connect(args.db_url)

    try:
        feature_set_ver = resolve_active_feature_set(conn)
        print(f"[trend] active feature_set={feature_set_ver}")

        trend_df = load_trend_metrics(conn, args.window_days)
        quality_scores = load_quality_scores(conn)

        print(f"[trend] trend_metric rows={len(trend_df)}, technologies={len(quality_scores)}")

        if len(trend_df) > 0:
            metric_scores = compute_from_metrics(trend_df)
            print(f"[trend] computed from metrics for {len(metric_scores)} entities")
        else:
            metric_scores = {}
            print("[trend] no trend_metric data — using quality_score fallback")

        df = merge_scores(metric_scores, quality_scores)
        out_path = write_parquet(df, snapshot_ver)

        if not args.dry_run:
            upsert_trend_summary(conn, df)
            register_feature_snapshot(conn, snapshot_ver, feature_set_ver, str(out_path))
        else:
            print("[trend] --dry-run: skipped DB writes")

        print(f"[trend] done. snapshot_ver={snapshot_ver}")
        return 0

    finally:
        conn.close()


if __name__ == "__main__":
    sys.exit(main())

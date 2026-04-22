#!/usr/bin/env python3
"""
Offline trend feature computation for TechPulse.

Reads time-series signals from the trend_metric table, computes statistical
features (growth, momentum, breakout, confidence) across multiple windows,
and writes results to:
  - entity_feature table (normalized feature store, multi-window)
  - trend_summary table (backward-compat projection from 90d composite)
  - data/features/trend_features_{snapshot_ver}.parquet (versioned artifact)

Features per (tech_id, window, source):
  growth_{W}d     - Recent acceleration vs. baseline (scale-invariant)
  momentum_{W}d   - EW log-space slope (scale-invariant trending direction)
  breakout_{W}d   - Z-score spike detection (statistical outlier)
  confidence_{W}d - Log-scaled evidence count (evidence strength)

Hard rules:
  - value = raw measured signal. Pipeline NEVER multiplies by confidence.
  - confidence = evidence strength, stored separately.
  - One shared snapshot_ver per pipeline run (passed from run_feature_jobs.py).

Usage:
  python compute_trend_features.py [--snapshot-ver VERSION] [--db-url URL]
"""

from __future__ import annotations

import argparse
import math
import os
import sys
from datetime import datetime, timedelta, timezone
from pathlib import Path

import polars as pl
import psycopg2
from psycopg2.extras import execute_values

sys.path.insert(0, str(Path(__file__).parent))

from _trend_window import DEFAULT_ANCHOR_METRIC_TYPES, find_effective_data_max

ROOT_DIR = Path(__file__).resolve().parents[2]
DEFAULT_DB_URL = os.getenv("DATABASE_URL", "postgresql://techpulse:techpulse@localhost:5432/techpulse")
FEATURES_DIR = ROOT_DIR / "data" / "features"

WINDOWS = [7, 30, 90]
# Known sources — used as fallback when the DB has no trend_metric rows yet.
_KNOWN_SOURCES = ["hn_mentions", "gh_events"]
FEATURE_SET_VERSION = "v2"


def load_trend_metrics(conn, window_days: int) -> pl.DataFrame:
    """Load trend_metric rows within the lookback window.

    Anchors the window at the latest data timestamp rather than NOW() so that
    historical pipeline runs produce meaningful scores. Uses the shared
    ``find_effective_data_max`` helper to reject isolated future-dated
    outliers (see ``_trend_window`` module docstring for rationale).
    """
    # Use the same window the caller cares about as the "preceding density"
    # threshold — an anchor is only trustworthy if the window right behind it
    # contains real signal. Anchor scan is filtered to hn_mentions (the
    # shared default in _trend_window.DEFAULT_ANCHOR_METRIC_TYPES); snapshot
    # or derived sources live in other tables and must not influence the
    # anchor choice.
    effective = find_effective_data_max(
        conn, window_days, min_preceding_rows=100
    )
    if effective is None:
        # Empty-table fallback: fresh pipeline before any trend data lands.
        anchor = datetime.now(timezone.utc)
        print("[trend] trend_metric empty or too sparse — anchoring to now()")
    else:
        anchor = effective
    if anchor.tzinfo is None:
        anchor = anchor.replace(tzinfo=timezone.utc)
    cutoff = anchor - timedelta(days=window_days)
    print(f"[trend] data anchor={anchor.date()}, window cutoff={cutoff.date()}")

    with conn.cursor() as cur:
        # Explicit metric_type allowlist. Snapshot sources (gh_hourly_activity
        # in entity_snapshot_signal) and derived sources (depends_on in
        # tech_adjacency) must not contribute to trend features. Keep this in
        # sync with _trend_window.DEFAULT_ANCHOR_METRIC_TYPES.
        cur.execute(
            """
            SELECT tech_id, metric_type, value, timestamp
            FROM trend_metric
            WHERE timestamp >= %s
              AND metric_type = ANY(%s::text[])
            ORDER BY tech_id, metric_type, timestamp
            """,
            (cutoff, list(DEFAULT_ANCHOR_METRIC_TYPES)),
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


def _safe_zscore_last(values: list[float]) -> float:
    """Z-score of the last value relative to the series, clamped to [-3, 3]."""
    if len(values) < 2:
        return 0.0
    mean = sum(values) / len(values)
    variance = sum((v - mean) ** 2 for v in values) / len(values)
    std = variance**0.5
    if std < 1e-12:
        return 0.0
    z = (values[-1] - mean) / std
    return max(-3.0, min(3.0, z))


def compute_window_features(
    tech_df: pl.DataFrame, window_days: int, anchor: datetime
) -> dict[str, float]:
    """Compute growth, momentum, breakout, confidence for a single (tech, source, window)."""
    cutoff = anchor - timedelta(days=window_days)
    filtered = tech_df.filter(pl.col("timestamp") >= cutoff)

    if filtered.is_empty():
        return {"growth": 0.0, "momentum": 0.5, "breakout": 0.0, "confidence": 0.0}

    # Weekly aggregation on ISO week boundaries, normalized by observed
    # days so that a partial trailing week is NOT deflated just because
    # it's short. Before this normalization a mid-week anchor summed
    # 1-3 days of data into the last bucket, z-scored the deflated tail
    # below the spike threshold, and drove breakout ≈ 0 catalog-wide
    # (only 17/8956 entities had non-zero breakout on alpha).
    weekly = (
        filtered.with_columns(pl.col("timestamp").dt.truncate("1w").alias("week"))
        .group_by("week")
        .agg(
            pl.col("value").sum().alias("agg_value"),
            pl.col("timestamp").n_unique().alias("observed_days"),
        )
        .sort("week")
    )
    if weekly.height > 0:
        weekly = weekly.with_columns(
            (pl.col("agg_value") / pl.col("observed_days").cast(pl.Float64) * 7.0).alias(
                "agg_value_normalized"
            )
        )
        values = weekly["agg_value_normalized"].to_list()
    else:
        values = []
    n = len(values)

    # Daily series for spike detection — weekly aggregation dilutes
    # single-day spikes (e.g. 1,1,1,...,100 across a week becomes a
    # modest 105 sum that z-scores at 1.0 and never trips the spike
    # threshold). Daily granularity preserves the spike.
    daily = (
        filtered.with_columns(pl.col("timestamp").dt.truncate("1d").alias("day"))
        .group_by("day")
        .agg(pl.col("value").sum().alias("agg_value"))
        .sort("day")
    )
    daily_values = daily["agg_value"].to_list() if daily.height > 0 else []

    if n < 2:
        return {"growth": 0.0, "momentum": 0.5, "breakout": 0.0, "confidence": 0.0}

    # --- Momentum: exponentially-weighted slope on log-scale ---
    decay = 0.85
    weights = [decay ** (n - 1 - i) for i in range(n)]
    log_values = [math.log1p(v) for v in values]

    xs = list(range(n))
    sum_w = sum(weights)
    mean_x = sum(w * x for w, x in zip(weights, xs)) / sum_w
    mean_y = sum(w * y for w, y in zip(weights, log_values)) / sum_w
    num = sum(w * (x - mean_x) * (y - mean_y) for w, x, y in zip(weights, xs, log_values))
    den = sum(w * (x - mean_x) ** 2 for w, x in zip(weights, xs))
    weighted_slope = num / den if den > 1e-12 else 0.0
    momentum = 1.0 / (1.0 + math.exp(-6.0 * weighted_slope))

    # --- Growth: recent 2-week avg vs. prior 4-week avg ---
    recent_weeks = values[max(0, n - 2) :]
    baseline_weeks = values[max(0, n - 6) : max(0, n - 2)]
    recent_avg = sum(recent_weeks) / len(recent_weeks)
    baseline_avg = sum(baseline_weeks) / len(baseline_weeks) if baseline_weeks else 0.0

    if baseline_avg > 1e-6:
        growth_ratio = recent_avg / baseline_avg
        growth = min(1.0, max(0.0, (growth_ratio - 0.5) / 1.5))
    else:
        growth = min(1.0, math.log1p(recent_avg) / 5.0)

    # --- Breakout: z-score spike detection on DAILY series ---
    # Weekly buckets absorb individual-day spikes, so run the z-score
    # on the daily values to keep sudden prominence visible.
    z = _safe_zscore_last(daily_values) if daily_values else 0.0
    breakout = max(0.0, min(1.0, (z - 1.0) / 2.0)) if z > 1.0 else 0.0

    # --- Confidence: log-scaled evidence count ---
    total_events = sum(values)
    confidence = min(1.0, math.log1p(total_events) / math.log1p(100))

    return {
        "growth": growth,
        "momentum": momentum,
        "breakout": breakout,
        "confidence": confidence,
    }


def compute_from_metrics(df: pl.DataFrame) -> dict[str, dict[str, dict[str, float]]]:
    """
    Compute multi-window features for each (tech_id, source).

    Returns: {tech_id: {source: {feature_name: value}}}
    where feature_name is like 'growth_7d', 'momentum_30d', etc.
    """
    # Determine data anchor
    max_ts = df["timestamp"].max()
    if max_ts is None:
        return {}
    anchor = max_ts if max_ts.tzinfo else max_ts.replace(tzinfo=timezone.utc)

    results: dict[str, dict[str, dict[str, float]]] = {}
    tech_ids = df["tech_id"].unique().to_list()

    for tech_id in tech_ids:
        tech_df = df.filter(pl.col("tech_id") == tech_id)
        results[tech_id] = {}

        # Derive sources from actual data for this entity
        available_sources = tech_df["metric_type"].unique().to_list()
        for source in available_sources:
            source_df = tech_df.filter(pl.col("metric_type") == source)
            if source_df.is_empty():
                continue

            source_features: dict[str, float] = {}
            source_confidences: dict[str, float] = {}
            for window in WINDOWS:
                feats = compute_window_features(source_df, window, anchor)
                source_features[f"growth_{window}d"] = feats["growth"]
                source_features[f"momentum_{window}d"] = feats["momentum"]
                source_features[f"breakout_{window}d"] = feats["breakout"]
                source_confidences[f"confidence_{window}d"] = feats["confidence"]

            # Store raw features + confidences
            results[tech_id][source] = {**source_features, **source_confidences}

        # Composite: average across available sources
        all_sources = [s for s in available_sources if s in results[tech_id]]
        if all_sources:
            composite: dict[str, float] = {}
            for window in WINDOWS:
                for feat_type in ["growth", "momentum", "breakout", "confidence"]:
                    key = f"{feat_type}_{window}d"
                    vals = [results[tech_id][s].get(key, 0.0) for s in all_sources]
                    composite[key] = sum(vals) / len(vals) if vals else 0.0
            results[tech_id]["composite"] = composite

    return results


def compute_from_quality(quality_scores: dict[str, float]) -> dict[str, dict[str, dict[str, float]]]:
    """
    Fallback when trend_metric is empty: derive scores from quality_score.

    Heavily discounted (x0.1) so quality-fallback entities never outrank
    entities with real metric data.
    """
    FALLBACK_DISCOUNT = 0.1
    results: dict[str, dict[str, dict[str, float]]] = {}

    for tech_id, qs in quality_scores.items():
        composite: dict[str, float] = {}
        for window in WINDOWS:
            composite[f"growth_{window}d"] = qs * 0.8 * FALLBACK_DISCOUNT
            composite[f"momentum_{window}d"] = qs * 0.6 * FALLBACK_DISCOUNT
            composite[f"breakout_{window}d"] = max(0.0, (qs - 0.7) * 3.3) * FALLBACK_DISCOUNT
            composite[f"confidence_{window}d"] = 0.0  # no evidence
        results[tech_id] = {"composite": composite}

    return results


def merge_features(
    metric_features: dict[str, dict[str, dict[str, float]]],
    quality_scores: dict[str, float],
) -> dict[str, dict[str, dict[str, float]]]:
    """
    Merge metric-derived and quality-fallback features.

    Entities with metric data use computed features.
    Entities without metric data fall back to quality-derived features.
    NO confidence baking — values stored raw.
    """
    fallback = compute_from_quality(quality_scores)
    all_ids = set(quality_scores.keys()) | set(metric_features.keys())

    merged: dict[str, dict[str, dict[str, float]]] = {}
    metrics_count = 0
    fallback_count = 0

    for tech_id in all_ids:
        if tech_id in metric_features and metric_features[tech_id]:
            merged[tech_id] = metric_features[tech_id]
            metrics_count += 1
        else:
            merged[tech_id] = fallback.get(tech_id, {"composite": {}})
            fallback_count += 1

    print(f"[trend] merge: {metrics_count} from metrics, {fallback_count} from quality fallback")
    return merged


def write_entity_feature(
    conn,
    features: dict[str, dict[str, dict[str, float]]],
    snapshot_ver: str,
) -> int:
    """Write multi-window features to entity_feature table."""
    rows = []
    now = datetime.now(timezone.utc)

    for tech_id, sources in features.items():
        for source_key, feat_map in sources.items():
            for feat_name, value in feat_map.items():
                # confidence features have confidence=1.0 (meta-confidence)
                if feat_name.startswith("confidence_"):
                    conf = 1.0
                else:
                    # Use the corresponding window's confidence as this feature's confidence
                    window = feat_name.split("_")[-1]  # e.g., '7d', '30d', '90d'
                    conf_key = f"confidence_{window}"
                    conf = feat_map.get(conf_key, 1.0)

                rows.append((
                    tech_id,
                    snapshot_ver,
                    FEATURE_SET_VERSION,
                    feat_name,
                    source_key,
                    value,
                    conf,
                    now,
                ))

    if not rows:
        return 0

    with conn.cursor() as cur:
        execute_values(
            cur,
            """
            INSERT INTO entity_feature
                (tech_id, snapshot_ver, feature_set_version, feature_name, source_key, value, confidence, computed_at)
            VALUES %s
            ON CONFLICT (tech_id, snapshot_ver, feature_set_version, feature_name, source_key)
            DO UPDATE SET
                value = EXCLUDED.value,
                confidence = EXCLUDED.confidence,
                computed_at = EXCLUDED.computed_at
            """,
            rows,
        )
    conn.commit()
    print(f"[trend] wrote {len(rows)} rows to entity_feature")
    return len(rows)


def upsert_trend_summary(
    conn,
    features: dict[str, dict[str, dict[str, float]]],
) -> None:
    """
    Backward-compat: populate trend_summary from 90d composite features.

    Only writes existing columns (growth_score, momentum_score, breakout_score, last_updated).
    """
    records = []
    now = datetime.now(timezone.utc)

    for tech_id, sources in features.items():
        composite = sources.get("composite", {})
        if not composite:
            continue
        records.append((
            tech_id,
            composite.get("growth_90d", 0.0),
            composite.get("momentum_90d", 0.0),
            composite.get("breakout_90d", 0.0),
            now,
        ))

    if not records:
        return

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
    print(f"[trend] upserted {len(records)} rows into trend_summary (backward-compat)")


def write_parquet(
    features: dict[str, dict[str, dict[str, float]]],
    snapshot_ver: str,
) -> Path:
    """Persist trend features to a versioned Parquet file."""
    FEATURES_DIR.mkdir(parents=True, exist_ok=True)

    rows = []
    for tech_id, sources in features.items():
        for source_key, feat_map in sources.items():
            for feat_name, value in feat_map.items():
                rows.append({
                    "tech_id": tech_id,
                    "source_key": source_key,
                    "feature_name": feat_name,
                    "value": value,
                })

    df = pl.DataFrame(rows) if rows else pl.DataFrame(
        schema={"tech_id": pl.Utf8, "source_key": pl.Utf8, "feature_name": pl.Utf8, "value": pl.Float64}
    )
    out_path = FEATURES_DIR / f"trend_features_{snapshot_ver}.parquet"
    df.write_parquet(out_path)
    print(f"[trend] wrote {len(df)} feature rows → {out_path}")
    return out_path


def register_feature_snapshot(
    conn, snapshot_ver: str, feature_set_ver: str, snapshot_url: str
) -> None:
    """Register (or update) the feature_snapshot row for this run."""
    with conn.cursor() as cur:
        cur.execute(
            """
            INSERT INTO feature_snapshot (version, feature_set_version, snapshot_url, created_by)
            VALUES (%s, %s, %s, %s)
            ON CONFLICT (version) DO UPDATE
                SET snapshot_url = EXCLUDED.snapshot_url,
                    created_by = EXCLUDED.created_by
            """,
            (snapshot_ver, feature_set_ver, snapshot_url, "compute_trend_features"),
        )
    conn.commit()
    print(f"[trend] registered feature_snapshot version={snapshot_ver}")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Compute offline trend features")
    parser.add_argument("--snapshot-ver", default=None)
    parser.add_argument("--window-days", type=int, default=90)
    parser.add_argument("--db-url", default=DEFAULT_DB_URL)
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args(argv)

    snapshot_ver = args.snapshot_ver or f"trend-{datetime.now(timezone.utc).strftime('%Y%m%dT%H%M%SZ')}"

    print(f"[trend] connecting to {args.db_url.split('@')[-1]} ...")
    conn = psycopg2.connect(args.db_url)

    try:
        # Use max window for data loading (we compute sub-windows from it)
        max_window = max(WINDOWS)
        trend_df = load_trend_metrics(conn, max(args.window_days, max_window))
        quality_scores = load_quality_scores(conn)

        print(f"[trend] trend_metric rows={len(trend_df)}, technologies={len(quality_scores)}")

        if len(trend_df) > 0:
            metric_features = compute_from_metrics(trend_df)
            print(f"[trend] computed multi-window features for {len(metric_features)} entities")
        else:
            metric_features = {}
            print("[trend] no trend_metric data — using quality_score fallback")

        features = merge_features(metric_features, quality_scores)
        out_path = write_parquet(features, snapshot_ver)

        if not args.dry_run:
            register_feature_snapshot(conn, snapshot_ver, FEATURE_SET_VERSION, str(out_path))
            write_entity_feature(conn, features, snapshot_ver)
            upsert_trend_summary(conn, features)
        else:
            print("[trend] --dry-run: skipped DB writes")

        print(f"[trend] done. snapshot_ver={snapshot_ver}")
        return 0

    finally:
        conn.close()


if __name__ == "__main__":
    sys.exit(main())

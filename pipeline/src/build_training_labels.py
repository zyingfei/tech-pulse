#!/usr/bin/env python3
"""
Build time-split training labels for the engagement ranker (Track A).

Uses trend_metric time-series data to create labels that measure *future*
engagement growth. The key idea: features are computed from data up to
time T (the "feature cutoff"), and labels measure what happened *after* T
(the "label window").

Label construction:
  For each entity, compute a label = log1p(future_mentions) where
  future_mentions = total trend_metric value in the label window.
  This is smoothed and normalized to [0, 1].

Time-split strategy:
  - feature_cutoff: the date before which features are computed
  - label_start: feature_cutoff (inclusive)
  - label_end: label_start + label_window_days

The labels are joined with a feature snapshot to produce a training dataset.
Entities with zero future mentions get label=0 (legitimate cold entities).

Usage:
  python build_training_labels.py --snapshot-ver VERSION [options]
"""

from __future__ import annotations

import argparse
import json
import math
import os
import sys
from datetime import datetime, timedelta, timezone
from pathlib import Path

import numpy as np
import psycopg2

sys.path.insert(0, str(Path(__file__).parent))

from evaluate_ranking import load_entity_features

DEFAULT_DB_URL = os.getenv("DATABASE_URL", "postgresql://techpulse:techpulse@localhost:5432/techpulse")
ROOT_DIR = Path(__file__).resolve().parents[2]


def resolve_latest_snapshot(conn) -> str:
    """Return the most recently created feature_snapshot version."""
    with conn.cursor() as cur:
        cur.execute("SELECT version FROM feature_snapshot ORDER BY created_at DESC LIMIT 1")
        row = cur.fetchone()
    if not row:
        raise RuntimeError("No feature_snapshot found — run feature jobs first")
    return row[0]


def find_data_range(conn) -> tuple[datetime, datetime]:
    """Find the min and max timestamps in trend_metric."""
    with conn.cursor() as cur:
        cur.execute("SELECT MIN(timestamp), MAX(timestamp) FROM trend_metric")
        row = cur.fetchone()
    if not row or not row[0]:
        raise RuntimeError("trend_metric table is empty — cannot build labels")
    mn, mx = row[0], row[1]
    # Ensure timezone-aware
    if mn.tzinfo is None:
        mn = mn.replace(tzinfo=timezone.utc)
    if mx.tzinfo is None:
        mx = mx.replace(tzinfo=timezone.utc)
    return mn, mx


def find_effective_data_max(
    conn,
    label_window_days: int,
    min_preceding_rows: int = 100,
) -> datetime | None:
    # A naive MAX(timestamp) is poisoned by isolated future-dated buckets
    # (e.g. the single-hour GH Archive ingest 2025-04-17 sits ~22 months
    # ahead of the HN tail at mid-2023). Anchoring the label window there
    # puts cutoff inside a data gap and every label collapses to zero.
    # Require the preceding label_window_days to hold ≥ min_preceding_rows
    # so the anchor is surrounded by real signal.
    with conn.cursor() as cur:
        cur.execute(
            """
            WITH buckets AS (
                SELECT timestamp AS ts
                FROM trend_metric
                GROUP BY timestamp
            )
            SELECT MAX(b.ts)
            FROM buckets b
            WHERE (
                SELECT COUNT(*) FROM trend_metric t
                WHERE t.timestamp >= b.ts - (%s * interval '1 day')
                  AND t.timestamp <  b.ts
            ) >= %s
            """,
            (label_window_days, min_preceding_rows),
        )
        row = cur.fetchone()
    if not row or not row[0]:
        return None
    eff_max = row[0]
    if eff_max.tzinfo is None:
        eff_max = eff_max.replace(tzinfo=timezone.utc)
    return eff_max


def compute_future_engagement(
    conn,
    label_start: datetime,
    label_end: datetime,
) -> dict[str, float]:
    """Sum trend_metric values per entity in the label window.

    Returns {tech_id: total_mentions} for entities with any activity.
    """
    with conn.cursor() as cur:
        cur.execute(
            """
            SELECT tech_id, SUM(value) AS total
            FROM trend_metric
            WHERE timestamp >= %s AND timestamp < %s
            GROUP BY tech_id
            HAVING SUM(value) > 0
            """,
            (label_start, label_end),
        )
        return {row[0]: float(row[1]) for row in cur.fetchall()}


def normalize_labels(raw_labels: dict[str, float]) -> dict[str, float]:
    """Log-normalize raw mention counts to [0, 1].

    Uses log1p for compression — same approach as quality_score in load_postgres.
    """
    if not raw_labels:
        return {}
    max_val = max(raw_labels.values())
    log_max = math.log1p(max_val)
    if log_max <= 0:
        return {k: 0.0 for k in raw_labels}
    return {k: min(1.0, math.log1p(v) / log_max) for k, v in raw_labels.items()}


def build_labeled_dataset(
    features: dict[str, dict[str, dict]],
    labels: dict[str, float],
    feature_order: list[str],
) -> tuple[np.ndarray, np.ndarray, list[str], list[str]]:
    """Join features with labels, producing (X, y, entity_ids, column_names).

    Only entities present in BOTH features and labels are included.
    Entities with zero labels are included if they appear in features
    (they legitimately have label=0).

    X layout: [value_1, ..., value_n, conf_1, ..., conf_n]
    """
    # All feature entities get a label (0 if no future mentions)
    entity_ids = sorted(features.keys())
    n_features = len(feature_order)
    n_entities = len(entity_ids)

    X = np.zeros((n_entities, 2 * n_features), dtype=np.float32)
    y = np.zeros(n_entities, dtype=np.float32)

    for i, eid in enumerate(entity_ids):
        feat_map = features[eid]
        for j, fname in enumerate(feature_order):
            feat = feat_map.get(fname)
            if feat:
                X[i, j] = feat["value"]
                X[i, n_features + j] = feat["confidence"]
        y[i] = labels.get(eid, 0.0)

    column_names = list(feature_order) + [f"{f}_conf" for f in feature_order]

    # Filter out rows where ALL features are zero (entities with no signal at all)
    row_sums = np.abs(X).sum(axis=1)
    mask = row_sums > 0
    X = X[mask]
    y = y[mask]
    entity_ids = [eid for eid, m in zip(entity_ids, mask) if m]

    return X, y, entity_ids, column_names


def load_feature_order(conn) -> list[str]:
    """Load canonical feature ordering from active feature_definition."""
    with conn.cursor() as cur:
        cur.execute(
            """
            SELECT feature_name
            FROM feature_definition
            WHERE feature_set_version = (
                SELECT feature_set_version FROM active_feature_set WHERE id = 'default'
            )
            ORDER BY feature_order ASC
            """
        )
        return [row[0] for row in cur.fetchall()]


def build_labels(
    db_url: str,
    snapshot_ver: str,
    label_window_days: int = 14,
    feature_cutoff: str | None = None,
    min_preceding_rows: int = 100,
) -> dict:
    """Main entry point. Returns summary dict with label statistics.

    If feature_cutoff is not provided, it is inferred from trend_metric
    data: effective_max_timestamp - label_window_days, where
    effective_max_timestamp is the most recent bucket whose preceding
    label_window_days contains ≥ min_preceding_rows (rejects isolated
    future-dated outliers).
    """
    conn = psycopg2.connect(db_url)
    try:
        # Determine time split
        data_min, data_max = find_data_range(conn)
        print(f"[labels] trend_metric range: {data_min.date()} to {data_max.date()}")

        effective_max: datetime
        if feature_cutoff:
            cutoff = datetime.fromisoformat(feature_cutoff).replace(tzinfo=timezone.utc)
            effective_max = cutoff + timedelta(days=label_window_days)
        else:
            eff = find_effective_data_max(conn, label_window_days, min_preceding_rows)
            if eff is None:
                raise RuntimeError(
                    f"No trend_metric bucket has ≥ {min_preceding_rows} rows in the "
                    f"preceding {label_window_days} days — data is too sparse to "
                    f"train a future-engagement ranker. Check upstream ingest "
                    f"(tech-pulse-lo9) or lower min_preceding_rows."
                )
            effective_max = eff
            cutoff = effective_max - timedelta(days=label_window_days)
            if effective_max < data_max:
                print(
                    f"[labels] effective_data_max={effective_max.date()} "
                    f"(naive MAX={data_max.date()} skipped as isolated outlier; "
                    f"requires ≥ {min_preceding_rows} rows in preceding "
                    f"{label_window_days} days)"
                )

        label_start = cutoff
        label_end = cutoff + timedelta(days=label_window_days)

        print(f"[labels] feature cutoff: {cutoff.date()}")
        print(f"[labels] label window: {label_start.date()} to {label_end.date()}")

        if label_end > effective_max + timedelta(days=1):
            print(
                f"[labels] WARNING: label window extends past effective data max "
                f"(effective_max={effective_max.date()}, label_end={label_end.date()})"
            )

        # Load features from the snapshot
        features = load_entity_features(conn, snapshot_ver)
        if not features:
            print(f"[labels] ERROR: no features for snapshot_ver={snapshot_ver}")
            return {"entity_count": 0, "error": "no_features"}
        print(f"[labels] loaded features for {len(features)} entities")

        # Compute future engagement labels
        raw_labels = compute_future_engagement(conn, label_start, label_end)
        print(f"[labels] {len(raw_labels)} entities with future activity in label window")

        # Normalize
        labels = normalize_labels(raw_labels)

        # Load feature ordering
        feature_order = load_feature_order(conn)
        if not feature_order:
            print("[labels] ERROR: no feature definitions found")
            return {"entity_count": 0, "error": "no_features"}

        # Build dataset
        X, y, entity_ids, column_names = build_labeled_dataset(
            features, labels, feature_order
        )

        print(f"[labels] dataset: {X.shape[0]} entities, {X.shape[1]} features")
        print(f"[labels] label stats: min={y.min():.4f}, max={y.max():.4f}, "
              f"mean={y.mean():.4f}, nonzero={np.count_nonzero(y)}")

        # Save to disk
        output_dir = ROOT_DIR / "data" / "training"
        output_dir.mkdir(parents=True, exist_ok=True)

        dataset_path = output_dir / f"labels_{snapshot_ver}.npz"
        np.savez_compressed(
            dataset_path,
            X=X,
            y=y,
            entity_ids=np.array(entity_ids),
            column_names=np.array(column_names),
        )
        print(f"[labels] saved dataset: {dataset_path}")

        # Save metadata
        meta = {
            "snapshot_ver": snapshot_ver,
            "feature_cutoff": cutoff.isoformat(),
            "label_start": label_start.isoformat(),
            "label_end": label_end.isoformat(),
            "label_window_days": label_window_days,
            "min_preceding_rows": min_preceding_rows,
            "effective_data_max": effective_max.isoformat(),
            "entity_count": len(entity_ids),
            "positive_labels": int(np.count_nonzero(y)),
            "feature_count": len(feature_order),
            "column_count": len(column_names),
            "data_range": {"min": data_min.isoformat(), "max": data_max.isoformat()},
        }
        meta_path = output_dir / f"labels_{snapshot_ver}.meta.json"
        with open(meta_path, "w") as f:
            json.dump(meta, f, indent=2)
        print(f"[labels] saved metadata: {meta_path}")

        return meta

    finally:
        conn.close()


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Build time-split training labels")
    parser.add_argument("--snapshot-ver", default=None, help="Feature snapshot version (default: latest)")
    parser.add_argument("--db-url", default=DEFAULT_DB_URL)
    parser.add_argument(
        "--label-window-days", type=int, default=14,
        help="Days of future data to use as labels (default: 14)",
    )
    parser.add_argument(
        "--feature-cutoff", default=None,
        help="ISO date for feature cutoff (default: auto from data)",
    )
    parser.add_argument(
        "--min-preceding-rows", type=int, default=100,
        help="Minimum trend_metric rows in the label_window_days preceding the "
             "effective anchor (default: 100). Guards against isolated "
             "future-dated outliers that would land the label window in a gap.",
    )
    args = parser.parse_args(argv)

    snapshot_ver = args.snapshot_ver
    if not snapshot_ver:
        conn = psycopg2.connect(args.db_url)
        try:
            snapshot_ver = resolve_latest_snapshot(conn)
            print(f"[labels] resolved latest snapshot: {snapshot_ver}")
        finally:
            conn.close()

    meta = build_labels(
        db_url=args.db_url,
        snapshot_ver=snapshot_ver,
        label_window_days=args.label_window_days,
        feature_cutoff=args.feature_cutoff,
        min_preceding_rows=args.min_preceding_rows,
    )

    if meta.get("entity_count", 0) == 0:
        return 1

    if meta["positive_labels"] < 10:
        print("[labels] WARNING: very few positive labels — model may be poor")

    return 0


if __name__ == "__main__":
    sys.exit(main())

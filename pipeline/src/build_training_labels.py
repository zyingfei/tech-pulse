#!/usr/bin/env python3
"""
Build time-split training labels for the engagement ranker (Track A).

Labels mix two signals:
  1. Trend: future HN mentions per entity in the label window
     (existing signal, stale at ~2023-06 in dogfood alpha).
  2. Engagement: actual dogfood user_event clicks / dwell / search / view
     (live signal from PR #65's V14 user_event store).

  y_combined = LABEL_TREND_WEIGHT * log1p(future_mentions)
             + LABEL_ENGAGEMENT_WEIGHT * log1p(engagement_value)

Weights default to 0.3 (trend) and 0.7 (engagement); both env-tunable.
When fewer than 10 entities have user events in the window (cold-start /
fresh install), engagement_weight is overridden to 0.0 at runtime and the
pipeline degenerates to trend-only labels until real feedback accumulates.

Time-split strategy (unchanged):
  - feature_cutoff: the date before which features are computed
  - label_start: feature_cutoff (inclusive)
  - label_end: label_start + label_window_days

The labels are joined with a feature snapshot to produce a training dataset.
Entities with zero combined score get label=0.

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

from _trend_window import DEFAULT_ANCHOR_METRIC_TYPES, find_effective_data_max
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


def compute_future_engagement(
    conn,
    label_start: datetime,
    label_end: datetime,
) -> dict[str, float]:
    """Sum trend_metric values per entity in the label window.

    Filters to ``hn_mentions`` only — snapshot-shaped or derived metric types
    (gh_hourly_activity, depends_on, etc.) live in other tables and must not
    become labels. See ``_trend_window.DEFAULT_ANCHOR_METRIC_TYPES`` and
    ``docs/architecture/signal_sources.md`` for the taxonomy.

    Returns {tech_id: total_mentions} for entities with any activity.
    """
    with conn.cursor() as cur:
        cur.execute(
            """
            SELECT tech_id, SUM(value) AS total
            FROM trend_metric
            WHERE metric_type = ANY(%s::text[])
              AND timestamp >= %s
              AND timestamp <  %s
            GROUP BY tech_id
            HAVING SUM(value) > 0
            """,
            (list(DEFAULT_ANCHOR_METRIC_TYPES), label_start, label_end),
        )
        return {row[0]: float(row[1]) for row in cur.fetchall()}


# Default per-event-type weights for engagement scoring.
# Event types are the lowercase strings the streaming-signal consumer persists
# into user_event.event_type (see V14__User_Event_Store.sql + frontend
# analytics.ts). Keep keys lowercase — the SQL matches on raw column value.
DEFAULT_ENGAGEMENT_WEIGHTS: dict[str, float] = {
    "click": 1.0,
    "dwell": 1.0,   # multiplied by capped minutes from payload_json
    "search": 0.3,
    "view": 0.1,
}

# Upper bound on dwell contribution (minutes). Caps adversarial / broken
# sessions where a tab was left open for hours.
DWELL_CAP_MINUTES: float = 10.0


def load_engagement_signals(
    conn,
    label_start: datetime,
    label_end: datetime,
    weights: dict[str, float] | None = None,
) -> dict[str, float]:
    """Aggregate user_event rows into per-entity engagement scores.

    Reads user_event rows with occurred_at in [label_start, label_end) where
    entity_id is set, and computes::

        score(entity) = Σ click_count
                      + Σ min(dwell_seconds / 60, DWELL_CAP_MINUTES)  (DWELL)
                      + Σ 0.3 for searches with an entity_id
                      + Σ 0.1 for views

    Weights default to DEFAULT_ENGAGEMENT_WEIGHTS; pass a dict to override.
    The aggregation is a single pass over user_event — event_type → weight
    mapping happens in SQL with CASE so unknown types contribute 0.

    Returns {} when the table is empty, missing, or has no matching rows —
    a cold-start pipeline with no user behavior yet should not raise.
    """
    w = {**DEFAULT_ENGAGEMENT_WEIGHTS, **(weights or {})}

    # SQL computes, per row, a contribution that is then summed per entity.
    # - DWELL: pulls dwell_seconds from payload_json and caps at the per-event
    #   ceiling (seconds, then converted to minutes via /60).
    # - Others: flat weight from %s params.
    # LOWER() on event_type is defensive — if a producer ever writes "Click"
    # we still catch it. Frontend and Java consumer pass through the string
    # as-is so in practice it's already lowercase (analytics.ts + V14 schema).
    dwell_cap_seconds = DWELL_CAP_MINUTES * 60.0
    try:
        with conn.cursor() as cur:
            cur.execute(
                """
                SELECT
                    entity_id,
                    SUM(
                        CASE LOWER(event_type)
                            WHEN 'click'  THEN %s
                            WHEN 'search' THEN %s
                            WHEN 'view'   THEN %s
                            WHEN 'dwell'  THEN
                                %s * (
                                    LEAST(
                                        COALESCE(
                                            NULLIF(payload_json->>'dwell_seconds', '')::float,
                                            0
                                        ),
                                        %s
                                    ) / 60.0
                                )
                            ELSE 0
                        END
                    ) AS score
                FROM user_event
                WHERE occurred_at >= %s
                  AND occurred_at <  %s
                  AND entity_id IS NOT NULL
                GROUP BY entity_id
                HAVING SUM(
                    CASE LOWER(event_type)
                        WHEN 'click'  THEN %s
                        WHEN 'search' THEN %s
                        WHEN 'view'   THEN %s
                        WHEN 'dwell'  THEN
                            %s * (
                                LEAST(
                                    COALESCE(
                                        NULLIF(payload_json->>'dwell_seconds', '')::float,
                                        0
                                    ),
                                    %s
                                ) / 60.0
                            )
                        ELSE 0
                    END
                ) > 0
                """,
                (
                    w.get("click", 0.0),
                    w.get("search", 0.0),
                    w.get("view", 0.0),
                    w.get("dwell", 0.0),
                    dwell_cap_seconds,
                    label_start,
                    label_end,
                    # repeated for HAVING clause
                    w.get("click", 0.0),
                    w.get("search", 0.0),
                    w.get("view", 0.0),
                    w.get("dwell", 0.0),
                    dwell_cap_seconds,
                ),
            )
            rows = cur.fetchall()
    except psycopg2.Error as exc:
        # Table missing (fresh DB without V14 migration applied yet) or any
        # other query-level error — degrade to empty so the pipeline still
        # produces trend-only labels.
        print(f"[labels] user_event query failed — degrading to empty engagement: {exc}")
        try:
            conn.rollback()
        except psycopg2.Error:
            pass
        return {}

    return {row[0]: float(row[1]) for row in rows if row[1] is not None}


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
                    f"No trend_metric bucket passes both anchor constraints "
                    f"(metric_type in DEFAULT_ANCHOR_METRIC_TYPES, ≥ "
                    f"{min_preceding_rows} rows and ≥ 2 distinct buckets in "
                    f"the preceding {label_window_days} days). Data is too "
                    f"sparse to train a future-engagement ranker. Check "
                    f"upstream ingest (tech-pulse-lo9), or if HN is indeed "
                    f"populated, run with lower min_preceding_rows."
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

        # Compute future engagement labels (trend-based: HN mention volume)
        raw_labels = compute_future_engagement(conn, label_start, label_end)
        print(f"[labels] {len(raw_labels)} entities with future activity in label window")

        # Load dogfood user_event signals (clicks / dwell / search / view).
        engagement_labels = load_engagement_signals(conn, label_start, label_end)

        trend_weight = float(os.getenv("LABEL_TREND_WEIGHT", "0.3"))
        engagement_weight = float(os.getenv("LABEL_ENGAGEMENT_WEIGHT", "0.7"))

        # Point-in-time alignment gate. Features are computed at `cutoff`;
        # labels are activity in [cutoff, cutoff + label_window_days]. Mixing
        # user_event rows (live 2026 behavior) into a label window anchored
        # on a stale trend tail (e.g. 2023 HN) is a leakage/mismatch bug:
        # features are 2023-era and labels would be 2026-era for the same
        # entity. When the trend cutoff is more than this many days stale
        # vs. now(), refuse to mix engagement into labels and document it.
        # Once upstream HN freshness lands (tech-pulse-lo9), this gate
        # closes and the feedback loop activates automatically.
        freshness_gate_days = int(os.getenv("LABEL_FRESHNESS_GATE_DAYS", "30"))
        cutoff_age_days = (datetime.now(timezone.utc) - cutoff).days
        stale_features = cutoff_age_days > freshness_gate_days

        # Cold-start fallback: with <10 entities engaged, the engagement
        # signal is too sparse to dominate labels. Fall back to trend-only
        # and let the real feedback loop kick in once dogfood accumulates.
        cold_start = len(engagement_labels) < 10
        if stale_features:
            print(
                f"[labels] feature cutoff is {cutoff_age_days}d stale "
                f"(> LABEL_FRESHNESS_GATE_DAYS={freshness_gate_days}); "
                f"skipping engagement labels to avoid time-mismatch leakage. "
                f"Features from {cutoff.date()} cannot be trained against "
                f"live 2026-era user_event data — fix upstream HN freshness "
                f"(tech-pulse-lo9) before relying on this path."
            )
            engagement_weight = 0.0
        elif cold_start:
            print(
                f"[labels] cold-start detected "
                f"(engagement_entities={len(engagement_labels)} < 10); "
                f"overriding engagement_weight → 0.0 (trend-only labels)"
            )
            engagement_weight = 0.0

        # label_source reflects what actually contributed, not what was requested.
        if stale_features:
            label_source = "trend_only_stale_features"
        elif cold_start or not engagement_labels:
            label_source = "trend_only"
        else:
            label_source = "combined"

        # Combine per-entity: union of both key sets, zero-fill missing.
        combined: dict[str, float] = {}
        for eid in set(raw_labels) | set(engagement_labels):
            t = raw_labels.get(eid, 0.0)
            e = engagement_labels.get(eid, 0.0)
            combined[eid] = trend_weight * t + engagement_weight * e

        print(
            f"[labels] label_source={label_source} "
            f"trend_weight={trend_weight} engagement_weight={engagement_weight} "
            f"(engagement_entities={len(engagement_labels)})"
        )

        # Normalize the combined signal
        labels = normalize_labels(combined)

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
            "label_source": label_source,
            "trend_weight": trend_weight,
            "engagement_weight": engagement_weight,
            "engagement_entities": len(engagement_labels),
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

#!/usr/bin/env python3
"""
Offline snapshot health evaluation for TechPulse.

Loads features from a candidate snapshot, applies ranking policy weights
with per-feature confidence gating, computes quality metrics, and stores
an evaluation_report in the database.

This evaluates global snapshot health (not per-query replay — that is a
separate follow-up). All metrics are computed over the full entity set
or the global top-K.

Metrics computed:
  coverage             - fraction of entities with ≥ 3 non-zero features
  zero_score_rate      - fraction of entities with final score = 0
  confidence_coverage  - fraction of top-10 weighted features with confidence > 0.5
  category_diversity   - entropy of category distribution in top-10
  category_count       - distinct categories represented in top-10
  duplicate_rate       - fraction of top-K with duplicate canonical names
  score_distribution   - {p25, p50, p75, max} of scored entities
  top_k_stability      - Jaccard similarity vs. baseline (via baseline_id)

Usage:
  python evaluate_ranking.py --snapshot-ver VERSION [--surface default] [--db-url URL]
"""

from __future__ import annotations

import argparse
import json
import math
import os
import sys
import uuid
from datetime import datetime, timezone
from pathlib import Path

import psycopg2

sys.path.insert(0, str(Path(__file__).parent))

from ranking_eval import compute_ndcg, compute_recall_at_k, compute_top_k_jaccard

DEFAULT_DB_URL = os.getenv("DATABASE_URL", "postgresql://techpulse:techpulse@localhost:5432/techpulse")


def load_entity_features(conn, snapshot_ver: str) -> dict[str, dict[str, dict]]:
    """Load all entity_feature rows for a snapshot.

    Returns: {tech_id: {feature_name: {'value': float, 'confidence': float}}}
    Only composite + graph source_keys.
    """
    with conn.cursor() as cur:
        cur.execute(
            """
            SELECT tech_id, feature_name, value, confidence
            FROM entity_feature
            WHERE snapshot_ver = %s
              AND source_key IN ('composite', 'graph')
            """,
            (snapshot_ver,),
        )
        rows = cur.fetchall()

    features: dict[str, dict[str, dict]] = {}
    for tech_id, feat_name, value, confidence in rows:
        if tech_id not in features:
            features[tech_id] = {}
        features[tech_id][feat_name] = {"value": float(value), "confidence": float(confidence)}

    return features


def load_policy_weights(conn, policy_version: str | None, surface: str | None) -> tuple[dict[str, float], str]:
    """Load ranking policy weights. Returns (weights, policy_version)."""
    if policy_version:
        with conn.cursor() as cur:
            cur.execute(
                "SELECT weights::text, version FROM ranking_policy WHERE version = %s",
                (policy_version,),
            )
            row = cur.fetchone()
        if row:
            return json.loads(row[0]), row[1]

    # Surface-aware fallback
    with conn.cursor() as cur:
        if surface:
            cur.execute(
                "SELECT weights::text, version FROM ranking_policy WHERE is_active = TRUE AND surface = %s LIMIT 1",
                (surface,),
            )
            row = cur.fetchone()
            if row:
                return json.loads(row[0]), row[1]

        cur.execute(
            "SELECT weights::text, version FROM ranking_policy WHERE is_active = TRUE ORDER BY created_at DESC LIMIT 1"
        )
        row = cur.fetchone()
    if not row:
        raise RuntimeError("No active ranking policy found")
    return json.loads(row[0]), row[1]


def load_categories(conn) -> dict[str, str | None]:
    """Load tech_id → category_id mapping."""
    with conn.cursor() as cur:
        cur.execute("SELECT id, category_id FROM technology")
        return {row[0]: row[1] for row in cur.fetchall()}


def load_canonical_names(conn) -> dict[str, str]:
    """Load tech_id → canonical_name mapping for duplicate detection."""
    with conn.cursor() as cur:
        cur.execute("SELECT id, LOWER(COALESCE(name, id)) FROM technology")
        return {row[0]: row[1] for row in cur.fetchall()}


def score_entity(features: dict[str, dict], weights: dict[str, float]) -> float:
    """Per-feature confidence gating: contribution = value × weight × confidence."""
    score = 0.0
    for feat_name, weight in weights.items():
        feat = features.get(feat_name)
        if feat:
            score += feat["value"] * weight * feat["confidence"]
    return score


def compute_metrics(
    features: dict[str, dict[str, dict]],
    weights: dict[str, float],
    categories: dict[str, str | None],
    baseline_top_k: list[str] | None = None,
    canonical_names: dict[str, str] | None = None,
) -> tuple[dict, list[dict]]:
    """Compute all snapshot health metrics. Returns (metrics_dict, top_k_snapshot)."""

    # Score all entities
    scored = []
    for tech_id, feat_map in features.items():
        s = score_entity(feat_map, weights)
        scored.append({"tech_id": tech_id, "score": s, "features": feat_map})
    scored.sort(key=lambda x: x["score"], reverse=True)

    total_entities = len(scored)
    if total_entities == 0:
        return {
            "coverage": 0.0,
            "zero_score_rate": 1.0,
            "confidence_coverage": 0.0,
            "category_diversity": 0.0,
            "category_count": 0,
            "duplicate_rate": 0.0,
            "score_distribution": {"p25": 0, "p50": 0, "p75": 0, "max": 0},
            "top_k_stability": 0.0,
            "ndcg_10": 0.0,
            "recall_10": 0.0,
            "entity_count": 0,
        }, []

    # Top-K
    top_k = 10
    top_results = scored[:top_k]
    top_k_ids = [r["tech_id"] for r in top_results]

    # --- Coverage: fraction of entities with ≥ 3 non-zero features ---
    entities_with_features = sum(
        1
        for feat_map in features.values()
        if sum(1 for f in feat_map.values() if f["value"] != 0.0) >= 3
    )
    coverage = entities_with_features / total_entities

    # --- Zero score rate: fraction of entities with final score = 0 ---
    zero_scored = sum(1 for s in scored if s["score"] == 0.0)
    zero_score_rate = zero_scored / total_entities

    # --- Confidence coverage: fraction of top-10 weighted features with confidence > 0.5 ---
    conf_count = 0
    conf_total = 0
    for r in top_results:
        for feat_name in weights:
            feat = r["features"].get(feat_name)
            if feat and feat["value"] != 0.0:
                conf_total += 1
                if feat["confidence"] > 0.5:
                    conf_count += 1
    confidence_coverage = conf_count / conf_total if conf_total > 0 else 0.0

    # --- Category diversity: entropy of category distribution in top-10 ---
    cat_counts: dict[str, int] = {}
    for r in top_results:
        cat = categories.get(r["tech_id"])
        cat_key = cat or "uncategorized"
        cat_counts[cat_key] = cat_counts.get(cat_key, 0) + 1
    entropy = 0.0
    for count in cat_counts.values():
        p = count / len(top_results)
        if p > 0:
            entropy -= p * math.log2(p)
    category_diversity = entropy

    # --- Category count: distinct categories in top-10 ---
    category_count = len(cat_counts)

    # --- Duplicate rate: fraction of top-K with duplicate canonical names ---
    if canonical_names:
        seen_names: set[str] = set()
        duplicates = 0
        for tid in top_k_ids:
            name = canonical_names.get(tid, tid)
            if name in seen_names:
                duplicates += 1
            seen_names.add(name)
        duplicate_rate = duplicates / len(top_k_ids) if top_k_ids else 0.0
    else:
        duplicate_rate = 0.0

    # --- Score distribution ---
    all_scores = [s["score"] for s in scored if s["score"] > 0]
    if all_scores:
        all_scores.sort()
        n = len(all_scores)
        score_dist = {
            "p25": all_scores[n // 4],
            "p50": all_scores[n // 2],
            "p75": all_scores[3 * n // 4],
            "max": all_scores[-1],
        }
    else:
        score_dist = {"p25": 0, "p50": 0, "p75": 0, "max": 0}

    # --- Top-K stability: Jaccard, NDCG, recall vs baseline ---
    top_k_stability = 0.0
    ndcg_10 = 0.0
    recall_10 = 0.0
    if baseline_top_k:
        top_k_stability = compute_top_k_jaccard(top_k_ids, baseline_top_k, top_k)
        recall_10 = compute_recall_at_k(top_k_ids, baseline_top_k, top_k)
        # NDCG: treat baseline entities as having decreasing relevance grades
        baseline_relevance = {tid: top_k - i for i, tid in enumerate(baseline_top_k[:top_k])}
        current_ordered_relevance = [baseline_relevance.get(s["tech_id"], 0.0) for s in scored]
        ideal_relevance = sorted(baseline_relevance.values(), reverse=True)
        while len(ideal_relevance) < len(current_ordered_relevance):
            ideal_relevance.append(0.0)
        ndcg_10 = compute_ndcg(current_ordered_relevance, ideal_relevance, top_k)

    metrics = {
        "coverage": round(coverage, 4),
        "zero_score_rate": round(zero_score_rate, 4),
        "confidence_coverage": round(confidence_coverage, 4),
        "category_diversity": round(category_diversity, 4),
        "category_count": category_count,
        "duplicate_rate": round(duplicate_rate, 4),
        "score_distribution": {k: round(v, 6) for k, v in score_dist.items()},
        "top_k_stability": round(top_k_stability, 4),
        "ndcg_10": round(ndcg_10, 4),
        "recall_10": round(recall_10, 4),
        "entity_count": total_entities,
    }

    top_k_snapshot = [
        {"tech_id": r["tech_id"], "score": round(r["score"], 6)} for r in top_results
    ]

    return metrics, top_k_snapshot


def find_baseline(conn, surface: str | None) -> tuple[str | None, list[str] | None]:
    """Find the most recent evaluation_report for comparison (baseline)."""
    with conn.cursor() as cur:
        cur.execute(
            """
            SELECT id, top_k_snapshot
            FROM evaluation_report
            WHERE (surface = %s OR surface IS NULL)
            ORDER BY created_at DESC
            LIMIT 1
            """,
            (surface,),
        )
        row = cur.fetchone()
    if not row:
        return None, None

    baseline_id = row[0]
    top_k = row[1]
    if isinstance(top_k, str):
        top_k = json.loads(top_k)
    if isinstance(top_k, list):
        return baseline_id, [item["tech_id"] for item in top_k if isinstance(item, dict)]
    return baseline_id, None


def store_report(
    conn,
    snapshot_ver: str,
    feature_set_ver: str,
    policy_version: str,
    surface: str | None,
    metrics: dict,
    top_k_snapshot: list[dict],
    baseline_id: str | None,
) -> str:
    """Store evaluation_report in the database. Returns the report ID."""
    report_id = f"eval-{uuid.uuid4().hex[:12]}"

    with conn.cursor() as cur:
        cur.execute(
            """
            INSERT INTO evaluation_report
                (id, feature_snapshot_ver, feature_set_ver, policy_version,
                 surface, metrics, top_k_snapshot, baseline_id, created_at)
            VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s)
            """,
            (
                report_id,
                snapshot_ver,
                feature_set_ver,
                policy_version,
                surface,
                json.dumps(metrics),
                json.dumps(top_k_snapshot),
                baseline_id,
                datetime.now(timezone.utc),
            ),
        )
    conn.commit()
    return report_id


def evaluate(
    db_url: str,
    snapshot_ver: str,
    surface: str | None = None,
    policy_version: str | None = None,
) -> dict:
    """Main evaluation entry point. Returns metrics dict."""
    conn = psycopg2.connect(db_url)
    try:
        # Load features
        features = load_entity_features(conn, snapshot_ver)
        if not features:
            print(f"[eval] WARNING: no entity_feature rows for snapshot_ver={snapshot_ver}")
            return {"coverage": 0.0, "entity_count": 0}

        print(f"[eval] loaded features for {len(features)} entities")

        # Load policy
        weights, resolved_policy = load_policy_weights(conn, policy_version, surface)
        print(f"[eval] using policy={resolved_policy}, {len(weights)} weights")

        # Load categories and canonical names
        categories = load_categories(conn)
        canonical_names = load_canonical_names(conn)

        # Find baseline for stability comparison
        baseline_id, baseline_top_k = find_baseline(conn, surface)

        # Compute metrics
        metrics, top_k_snapshot = compute_metrics(
            features, weights, categories, baseline_top_k, canonical_names,
        )

        # Determine feature_set_version
        with conn.cursor() as cur:
            cur.execute(
                "SELECT feature_set_version FROM feature_snapshot WHERE version = %s",
                (snapshot_ver,),
            )
            row = cur.fetchone()
        feature_set_ver = row[0] if row else "unknown"

        # Store report
        report_id = store_report(
            conn, snapshot_ver, feature_set_ver, resolved_policy,
            surface, metrics, top_k_snapshot, baseline_id,
        )

        print(f"[eval] report_id={report_id}")
        print(f"[eval] metrics:")
        for k, v in metrics.items():
            print(f"  {k}: {v}")
        print(f"[eval] top-10:")
        for i, item in enumerate(top_k_snapshot[:10], 1):
            print(f"  {i:2d}. {item['tech_id']:<30} score={item['score']:.6f}")

        return metrics

    finally:
        conn.close()


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Evaluate ranking quality for a feature snapshot")
    parser.add_argument("--snapshot-ver", required=True, help="Feature snapshot version to evaluate")
    parser.add_argument("--surface", default=None, help="Surface for policy selection")
    parser.add_argument("--policy-version", default=None, help="Explicit policy version to evaluate")
    parser.add_argument("--db-url", default=DEFAULT_DB_URL)
    args = parser.parse_args(argv)

    metrics = evaluate(
        db_url=args.db_url,
        snapshot_ver=args.snapshot_ver,
        surface=args.surface,
        policy_version=args.policy_version,
    )

    if metrics.get("entity_count", 0) == 0:
        print("[eval] WARNING: no entities scored")
        return 1

    return 0


if __name__ == "__main__":
    sys.exit(main())

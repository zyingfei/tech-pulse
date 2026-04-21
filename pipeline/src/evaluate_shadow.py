#!/usr/bin/env python3
"""
Shadow evaluation: compare ONNX model vs LinearScorer on the same snapshot.

Reports rank correlation, top-K overlap, score MSE, and rank inversions.
Stores a comparison evaluation_report in the database with model_id set.

Usage:
  python evaluate_shadow.py --snapshot-ver VERSION --model-path PATH [--model-id ID]
"""

from __future__ import annotations

import argparse
import json
import os
import sys
import uuid
from datetime import datetime, timezone
from pathlib import Path

import psycopg2

sys.path.insert(0, str(Path(__file__).parent))

from evaluate_ranking import load_entity_features, load_policy_weights
from ranking_eval import (
    compute_ndcg,
    compute_spearman,
    compute_top_k_jaccard,
    score_linear,
    score_onnx_batch,
)

DEFAULT_DB_URL = os.getenv("DATABASE_URL", "postgresql://techpulse:techpulse@localhost:5432/techpulse")


def load_feature_schema(schema_path: Path) -> dict:
    """Load the feature_schema.json written alongside the ONNX artifact."""
    with open(schema_path) as f:
        return json.load(f)


def evaluate_shadow(
    db_url: str,
    snapshot_ver: str,
    model_path: str,
    model_id: str,
    surface: str | None = None,
) -> dict:
    """Compare ONNX model vs LinearScorer. Returns metrics dict."""
    conn = psycopg2.connect(db_url)
    try:
        features = load_entity_features(conn, snapshot_ver)
        if not features:
            print(f"[shadow] WARNING: no features for snapshot_ver={snapshot_ver}")
            return {"entity_count": 0}

        weights, policy_version = load_policy_weights(conn, None, surface)
        print(f"[shadow] loaded {len(features)} entities, policy={policy_version}")

        entity_ids = sorted(features.keys())

        # Score with LinearScorer
        linear_scores = {eid: score_linear(features[eid], weights) for eid in entity_ids}

        # Load feature schema
        schema_path = Path(model_path).with_suffix(".schema.json")
        if not schema_path.exists():
            print(f"[shadow] ERROR: feature schema not found: {schema_path}")
            return {"entity_count": 0, "error": "missing_schema"}

        feature_schema = load_feature_schema(schema_path)
        print(f"[shadow] schema hash: {feature_schema['feature_schema_hash']}")

        # Score with ONNX model
        onnx_scores = score_onnx_batch(features, entity_ids, feature_schema, model_path)

        # Compute comparison metrics
        linear_list = [linear_scores[eid] for eid in entity_ids]
        onnx_list = [onnx_scores[eid] for eid in entity_ids]

        # Rank by each scorer
        linear_ranked = sorted(entity_ids, key=lambda e: linear_scores[e], reverse=True)
        onnx_ranked = sorted(entity_ids, key=lambda e: onnx_scores[e], reverse=True)

        # Score MSE
        mse = sum((a - b) ** 2 for a, b in zip(linear_list, onnx_list)) / len(entity_ids)

        # Spearman rank correlation
        spearman = compute_spearman(linear_list, onnx_list)

        # Top-K Jaccard overlap
        jaccard_10 = compute_top_k_jaccard(linear_ranked, onnx_ranked, 10)
        jaccard_25 = compute_top_k_jaccard(linear_ranked, onnx_ranked, 25)
        jaccard_50 = compute_top_k_jaccard(linear_ranked, onnx_ranked, 50)

        # NDCG: use linear scores as "ground truth" (how well does ONNX replicate the ranker?)
        ndcg_10 = compute_ndcg(onnx_list, linear_list, 10)

        # Rank inversions in top-10 (positions where ONNX disagrees with linear order)
        inversions = 0
        for i, eid in enumerate(onnx_ranked[:10]):
            linear_pos = linear_ranked.index(eid) if eid in linear_ranked[:20] else 20
            if abs(linear_pos - i) > 2:
                inversions += 1

        metrics = {
            "entity_count": len(entity_ids),
            "score_mse": round(mse, 8),
            "spearman_correlation": round(spearman, 6),
            "jaccard_10": round(jaccard_10, 4),
            "jaccard_25": round(jaccard_25, 4),
            "jaccard_50": round(jaccard_50, 4),
            "ndcg_10": round(ndcg_10, 6),
            "rank_inversions_top10": inversions,
            "model_id": model_id,
            "policy_version": policy_version,
            "feature_schema_hash": feature_schema["feature_schema_hash"],
        }

        # Store as evaluation_report
        report_id = f"shadow-{uuid.uuid4().hex[:12]}"
        with conn.cursor() as cur:
            cur.execute(
                """
                INSERT INTO evaluation_report
                    (id, feature_snapshot_ver, feature_set_ver, policy_version,
                     surface, metrics, model_id, created_at)
                VALUES (%s, %s, %s, %s, %s, %s, %s, %s)
                """,
                (
                    report_id,
                    snapshot_ver,
                    feature_schema["feature_set_version"],
                    policy_version,
                    surface,
                    json.dumps(metrics),
                    model_id,
                    datetime.now(timezone.utc),
                ),
            )
        conn.commit()

        print(f"[shadow] report_id={report_id}")
        print(f"[shadow] metrics:")
        for k, v in metrics.items():
            print(f"  {k}: {v}")

        # Show top-10 comparison
        print(f"\n[shadow] Top-10 comparison (Linear vs ONNX):")
        print(f"  {'Rank':<5} {'Linear':<30} {'ONNX':<30}")
        for i in range(min(10, len(entity_ids))):
            lin_eid = linear_ranked[i]
            onnx_eid = onnx_ranked[i]
            marker = " ✓" if lin_eid == onnx_eid else " ✗"
            print(f"  {i+1:<5} {lin_eid:<30} {onnx_eid:<30}{marker}")

        return metrics

    finally:
        conn.close()


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Shadow evaluation: ONNX model vs LinearScorer")
    parser.add_argument("--snapshot-ver", required=True)
    parser.add_argument("--model-path", required=True, help="Path to .onnx model file")
    parser.add_argument("--model-id", default="linear-distill-v1")
    parser.add_argument("--surface", default=None)
    parser.add_argument("--db-url", default=DEFAULT_DB_URL)
    args = parser.parse_args(argv)

    if not Path(args.model_path).exists():
        print(f"[shadow] ERROR: model not found: {args.model_path}")
        return 1

    metrics = evaluate_shadow(
        db_url=args.db_url,
        snapshot_ver=args.snapshot_ver,
        model_path=args.model_path,
        model_id=args.model_id,
        surface=args.surface,
    )

    if metrics.get("entity_count", 0) == 0:
        return 1

    # Warn if ONNX diverges significantly from LinearScorer
    if metrics.get("spearman_correlation", 0) < 0.95:
        print(f"[shadow] WARNING: low rank correlation ({metrics['spearman_correlation']:.4f})")

    return 0


if __name__ == "__main__":
    sys.exit(main())

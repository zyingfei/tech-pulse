#!/usr/bin/env python3
"""
Compare two ranking policies on the same feature snapshot.

Runs evaluate_ranking for each policy, then prints a side-by-side
comparison of metrics and top-K overlap.

Usage:
  python compare_policies.py --snapshot-ver VERSION --policy-a V1 --policy-b V2 [--db-url URL]
"""

from __future__ import annotations

import argparse
import json
import os
import sys
from pathlib import Path

import psycopg2

sys.path.insert(0, str(Path(__file__).parent))

from evaluate_ranking import (
    compute_metrics,
    load_categories,
    load_entity_features,
    load_policy_weights,
)

DEFAULT_DB_URL = os.getenv("DATABASE_URL", "postgresql://techpulse:techpulse@localhost:5432/techpulse")


def compare(
    db_url: str,
    snapshot_ver: str,
    policy_a: str,
    policy_b: str,
) -> dict:
    """Run evaluation with two policies and return comparison."""
    conn = psycopg2.connect(db_url)
    try:
        features = load_entity_features(conn, snapshot_ver)
        if not features:
            print(f"[compare] No features for snapshot_ver={snapshot_ver}")
            return {}

        categories = load_categories(conn)
        weights_a, ver_a = load_policy_weights(conn, policy_a, None)
        weights_b, ver_b = load_policy_weights(conn, policy_b, None)

        metrics_a, top_k_a = compute_metrics(features, weights_a, categories)
        metrics_b, top_k_b = compute_metrics(features, weights_b, categories)

        # Cross-stability: Jaccard of top-K between A and B
        ids_a = {item["tech_id"] for item in top_k_a}
        ids_b = {item["tech_id"] for item in top_k_b}
        union = ids_a | ids_b
        jaccard = len(ids_a & ids_b) / len(union) if union else 1.0

        print(f"\n{'Metric':<30} {'Policy A (' + ver_a + ')':<20} {'Policy B (' + ver_b + ')':<20}")
        print("-" * 70)
        all_keys = sorted(set(metrics_a.keys()) | set(metrics_b.keys()))
        for key in all_keys:
            va = metrics_a.get(key, "—")
            vb = metrics_b.get(key, "—")
            if isinstance(va, dict):
                va = json.dumps(va)
            if isinstance(vb, dict):
                vb = json.dumps(vb)
            print(f"  {key:<28} {str(va):<20} {str(vb):<20}")

        print(f"\n  Cross-policy Jaccard (top-10): {jaccard:.4f}")

        print(f"\n  Top-10 Policy A ({ver_a}):")
        for i, item in enumerate(top_k_a[:10], 1):
            marker = " *" if item["tech_id"] in ids_b else ""
            print(f"    {i:2d}. {item['tech_id']:<30} score={item['score']:.6f}{marker}")

        print(f"\n  Top-10 Policy B ({ver_b}):")
        for i, item in enumerate(top_k_b[:10], 1):
            marker = " *" if item["tech_id"] in ids_a else ""
            print(f"    {i:2d}. {item['tech_id']:<30} score={item['score']:.6f}{marker}")

        print("\n  (* = also in other policy's top-10)")

        return {
            "policy_a": {"version": ver_a, "metrics": metrics_a, "top_k": top_k_a},
            "policy_b": {"version": ver_b, "metrics": metrics_b, "top_k": top_k_b},
            "cross_jaccard": jaccard,
        }
    finally:
        conn.close()


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Compare two ranking policies")
    parser.add_argument("--snapshot-ver", required=True)
    parser.add_argument("--policy-a", required=True, help="First policy version")
    parser.add_argument("--policy-b", required=True, help="Second policy version")
    parser.add_argument("--db-url", default=DEFAULT_DB_URL)
    args = parser.parse_args(argv)

    result = compare(args.db_url, args.snapshot_ver, args.policy_a, args.policy_b)
    return 0 if result else 1


if __name__ == "__main__":
    sys.exit(main())

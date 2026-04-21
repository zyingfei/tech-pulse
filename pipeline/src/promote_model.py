#!/usr/bin/env python3
"""
Model promotion: champion/challenger with leakage gate (Track A).

Promotes a candidate model to active status on a surface by:
  1. Checking the model's leakage safety (alias != 'experimental-leakage-prone')
  2. Running shadow evaluation against the current champion
  3. Comparing metrics against promotion thresholds
  4. Updating ranking_policy to route scoring to the new model

Promotion modes:
  check   - Evaluate only, report metrics, no promotion
  promote - Promote if all gates pass
  force   - Promote regardless of gates (with warnings)

Leakage gate:
  Models trained on the latest snapshot (Phase 2b) have
  alias='experimental-leakage-prone' and CANNOT be promoted in 'promote' mode.
  Only models trained on historical feature snapshots (Phase 2c) pass the gate.
  'force' mode bypasses this for testing purposes (with a loud warning).

Usage:
  python promote_model.py --model-id ID --surface SURFACE [--mode check|promote|force]
"""

from __future__ import annotations

import argparse
import json
import os
import sys
from pathlib import Path

import psycopg2

sys.path.insert(0, str(Path(__file__).parent))

DEFAULT_DB_URL = os.getenv("DATABASE_URL", "postgresql://techpulse:techpulse@localhost:5432/techpulse")


def load_model_info(conn, model_id: str) -> dict | None:
    """Load model_registry_entry for the given model_id."""
    with conn.cursor() as cur:
        cur.execute(
            """
            SELECT model_id, version, artifact_url, metrics::text,
                   status, feature_snapshot_ver, alias
            FROM model_registry_entry
            WHERE model_id = %s
            """,
            (model_id,),
        )
        row = cur.fetchone()
    if not row:
        return None
    return {
        "model_id": row[0],
        "version": row[1],
        "artifact_url": row[2],
        "metrics": json.loads(row[3]) if row[3] else {},
        "status": row[4],
        "feature_snapshot_ver": row[5],
        "alias": row[6],
    }


def load_current_champion(conn, surface: str) -> dict | None:
    """Load the current active model for a surface (if any)."""
    with conn.cursor() as cur:
        cur.execute(
            """
            SELECT model_ref
            FROM ranking_policy
            WHERE is_active = TRUE AND surface = %s AND model_ref IS NOT NULL
            ORDER BY created_at DESC
            LIMIT 1
            """,
            (surface,),
        )
        row = cur.fetchone()
    if not row or not row[0]:
        return None
    return load_model_info(conn, row[0])


def load_shadow_evaluation(conn, model_id: str) -> dict | None:
    """Load the most recent shadow evaluation for a model."""
    with conn.cursor() as cur:
        cur.execute(
            """
            SELECT metrics::text
            FROM evaluation_report
            WHERE model_id = %s
            ORDER BY created_at DESC
            LIMIT 1
            """,
            (model_id,),
        )
        row = cur.fetchone()
    if not row:
        return None
    return json.loads(row[0]) if row[0] else None


def check_leakage_gate(model_info: dict) -> tuple[bool, str]:
    """Check if the model is safe for promotion.

    Returns (passed, reason).
    """
    alias = model_info.get("alias")
    if alias == "experimental-leakage-prone":
        return False, (
            "Model has alias='experimental-leakage-prone'. "
            "It was trained on the latest snapshot (features and labels overlap in time). "
            "Train on historical feature snapshots to make it promotable."
        )
    return True, "leakage gate passed"


def check_quality_gates(
    shadow_metrics: dict,
    min_spearman: float = 0.3,
    min_ndcg_10: float = 0.5,
    min_entities: int = 50,
) -> tuple[bool, list[str]]:
    """Check quality thresholds for promotion.

    Returns (passed, list_of_failures).
    """
    failures = []

    entity_count = shadow_metrics.get("entity_count", 0)
    if entity_count < min_entities:
        failures.append(f"entity_count={entity_count} < {min_entities}")

    spearman = shadow_metrics.get("spearman_correlation", 0)
    if spearman < min_spearman:
        failures.append(f"spearman={spearman:.4f} < {min_spearman}")

    ndcg = shadow_metrics.get("ndcg_10", 0)
    if ndcg < min_ndcg_10:
        failures.append(f"ndcg_10={ndcg:.4f} < {min_ndcg_10}")

    return len(failures) == 0, failures


def promote_to_active(conn, model_id: str, surface: str) -> None:
    """Update model_registry_entry status and set model_ref on ranking_policy."""
    with conn.cursor() as cur:
        # Update model status
        cur.execute(
            """
            UPDATE model_registry_entry
            SET status = 'active'
            WHERE model_id = %s
            """,
            (model_id,),
        )

        # Retire current champion (if any)
        cur.execute(
            """
            UPDATE model_registry_entry
            SET status = 'retired'
            WHERE model_id IN (
                SELECT model_ref FROM ranking_policy
                WHERE is_active = TRUE AND surface = %s AND model_ref IS NOT NULL
                  AND model_ref != %s
            )
            """,
            (surface, model_id),
        )

        # Set model_ref on the active policy for this surface
        cur.execute(
            """
            UPDATE ranking_policy
            SET model_ref = %s
            WHERE is_active = TRUE AND surface = %s
            """,
            (model_id, surface),
        )

        rows_updated = cur.rowcount
        if rows_updated == 0:
            print(f"[promote] WARNING: no active ranking_policy found for surface={surface}")
            print("  The model is registered but not wired to any policy.")

    conn.commit()
    print(f"[promote] model {model_id} promoted to active on surface={surface}")


def promote(
    db_url: str,
    model_id: str,
    surface: str,
    mode: str = "check",
) -> int:
    """Main promotion entry point. Returns 0 on success, 1 on gate failure."""
    conn = psycopg2.connect(db_url)
    try:
        # Load model info
        model_info = load_model_info(conn, model_id)
        if not model_info:
            print(f"[promote] ERROR: model not found: {model_id}")
            return 1

        print(f"[promote] model: {model_id}")
        print(f"[promote]   version: {model_info['version']}")
        print(f"[promote]   status: {model_info['status']}")
        print(f"[promote]   alias: {model_info.get('alias', 'none')}")
        print(f"[promote]   snapshot: {model_info['feature_snapshot_ver']}")

        # Load current champion
        champion = load_current_champion(conn, surface)
        if champion:
            print(f"[promote] current champion: {champion['model_id']} (status={champion['status']})")
        else:
            print(f"[promote] no current champion on surface={surface}")

        # Gate 1: Leakage check
        leakage_ok, leakage_reason = check_leakage_gate(model_info)
        print(f"\n[promote] leakage gate: {'PASS' if leakage_ok else 'FAIL'}")
        if not leakage_ok:
            print(f"  {leakage_reason}")

        # Gate 2: Shadow evaluation metrics
        shadow_metrics = load_shadow_evaluation(conn, model_id)
        if shadow_metrics:
            print(f"\n[promote] shadow evaluation metrics:")
            for k, v in shadow_metrics.items():
                if k not in ("model_id", "policy_version", "feature_schema_hash"):
                    print(f"  {k}: {v}")
            quality_ok, quality_failures = check_quality_gates(shadow_metrics)
            print(f"\n[promote] quality gates: {'PASS' if quality_ok else 'FAIL'}")
            for f in quality_failures:
                print(f"  FAILED: {f}")
        else:
            quality_ok = False
            quality_failures = ["no shadow evaluation found"]
            print("\n[promote] WARNING: no shadow evaluation found for this model")
            print("  Run evaluate_shadow.py first.")

        # Decision
        all_gates_pass = leakage_ok and quality_ok

        if mode == "check":
            print(f"\n[promote] mode=check: {'all gates pass' if all_gates_pass else 'some gates failed'}")
            return 0 if all_gates_pass else 1

        if mode == "promote":
            if not all_gates_pass:
                print(f"\n[promote] mode=promote: gates failed, not promoting")
                if not leakage_ok:
                    print("  Use --mode=force to bypass leakage gate (testing only)")
                return 1
            promote_to_active(conn, model_id, surface)
            return 0

        if mode == "force":
            if not leakage_ok:
                print("\n[promote] WARNING: FORCING promotion despite leakage gate failure")
                print("  This model may have data leakage — monitor carefully")
            if not quality_ok:
                print("\n[promote] WARNING: FORCING promotion despite quality gate failures")
                for f in quality_failures:
                    print(f"    {f}")
            promote_to_active(conn, model_id, surface)
            return 0

        return 1

    finally:
        conn.close()


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Promote model to active on a surface")
    parser.add_argument("--model-id", required=True, help="Model ID to promote")
    parser.add_argument("--surface", required=True, help="Surface to promote on")
    parser.add_argument(
        "--mode",
        choices=["check", "promote", "force"],
        default="check",
        help="Promotion mode (default: check)",
    )
    parser.add_argument("--db-url", default=DEFAULT_DB_URL)
    args = parser.parse_args(argv)

    return promote(
        db_url=args.db_url,
        model_id=args.model_id,
        surface=args.surface,
        mode=args.mode,
    )


if __name__ == "__main__":
    sys.exit(main())

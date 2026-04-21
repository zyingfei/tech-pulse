#!/usr/bin/env python3
"""
TechPulse offline feature job orchestrator.

Runs graph and trend feature jobs with a single shared snapshot_ver,
then optionally promotes the snapshot. Promotion is NOT automatic —
it requires an explicit --promote flag with a mode (bootstrap/warn/enforce).

Pipeline order:
  1. Register shared feature_snapshot
  2. compute_graph_features → entity_feature + tech_graph_feature
  3. compute_trend_features → entity_feature + trend_summary

Idempotency:
  If --snapshot-ver is provided and a matching feature_snapshot row already
  exists, the run is skipped unless --force is passed.

Usage:
  python run_feature_jobs.py [options]

Options:
  --snapshot-ver VERSION    Explicit version label (default: auto timestamp)
  --db-url URL              PostgreSQL connection URL
  --window-days N           Lookback window for trend calculation (default: 90)
  --dry-run                 Compute features but skip all DB writes
  --force                   Re-run even if snapshot version already exists
  --jobs {graph,trend,all}  Which jobs to run (default: all)
  --promote MODE            Promote after jobs complete (bootstrap/warn/enforce)
  --surface SURFACE         Surface for promotion (default: 'default')
"""

from __future__ import annotations

import argparse
import os
import sys
from datetime import datetime, timezone
from pathlib import Path

import psycopg2

ROOT_DIR = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(Path(__file__).parent))

import compute_graph_features as graph_job
import compute_trend_features as trend_job

DEFAULT_DB_URL = os.getenv("DATABASE_URL", "postgresql://techpulse:techpulse@localhost:5432/techpulse")


def snapshot_exists(conn, snapshot_ver: str) -> bool:
    """Check whether a feature_snapshot row already exists for this version."""
    with conn.cursor() as cur:
        cur.execute(
            "SELECT 1 FROM feature_snapshot WHERE version = %s LIMIT 1",
            (snapshot_ver,),
        )
        return cur.fetchone() is not None


def load_active_feature_set_version(conn) -> str:
    """Return the feature_set_version from the active_feature_set row.

    active_feature_set is the DB-authoritative source of truth for which
    feature schema the pipeline should write against.  The old FEATURE_SET_VERSION
    constant was hardcoded to 'v2' and drifted out of sync when the DB row still
    pointed at 'v1'.  Reading from the DB here keeps snapshot registration,
    feature contract loading, and entity_feature writes all on the same version.
    """
    with conn.cursor() as cur:
        cur.execute("SELECT feature_set_version FROM active_feature_set WHERE id = 'default'")
        row = cur.fetchone()
    if not row:
        raise RuntimeError("active_feature_set has no 'default' row — run Flyway migrations first")
    return row[0]


def register_shared_snapshot(conn, snapshot_ver: str, feature_set_version: str) -> None:
    """Pre-register the shared feature_snapshot so FK constraints are satisfied."""
    with conn.cursor() as cur:
        cur.execute(
            """
            INSERT INTO feature_snapshot (version, feature_set_version, created_by)
            VALUES (%s, %s, %s)
            ON CONFLICT (version) DO UPDATE
                SET created_by = EXCLUDED.created_by
            """,
            (snapshot_ver, feature_set_version, "run_feature_jobs"),
        )
    conn.commit()
    print(f"[runner] registered shared feature_snapshot: {snapshot_ver} (feature_set={feature_set_version})")


def load_feature_contract(conn) -> list[dict]:
    """
    Load the active feature_set and its ordered feature_definitions.

    Returns a list of dicts with keys: feature_name, feature_order, data_type, owner.
    """
    with conn.cursor() as cur:
        cur.execute(
            """
            SELECT fd.feature_name, fd.feature_order, fd.data_type, fd.owner
            FROM feature_definition fd
            JOIN active_feature_set afs ON afs.feature_set_version = fd.feature_set_version
            ORDER BY fd.feature_order ASC
            """
        )
        return [
            {
                "feature_name": row[0],
                "feature_order": row[1],
                "data_type": row[2],
                "owner": row[3],
            }
            for row in cur.fetchall()
        ]


def print_contract(contract: list[dict]) -> None:
    print("\n[runner] Active feature contract:")
    for f in contract:
        print(f"  [{f['feature_order']:2d}] {f['feature_name']:<25} ({f['data_type']}) — owner: {f['owner']}")
    print()


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="TechPulse offline feature job runner")
    parser.add_argument("--snapshot-ver", default=None)
    parser.add_argument("--db-url", default=DEFAULT_DB_URL)
    parser.add_argument(
        "--window-days",
        type=int,
        default=int(os.getenv("PIPELINE_TREND_WINDOW_DAYS", "90")),
    )
    parser.add_argument("--dry-run", action="store_true")
    parser.add_argument("--force", action="store_true")
    parser.add_argument(
        "--jobs",
        choices=["graph", "trend", "all"],
        default="all",
    )
    parser.add_argument(
        "--promote",
        choices=["bootstrap", "warn", "enforce"],
        default=None,
        help="Promote snapshot after jobs complete (mode: bootstrap/warn/enforce)",
    )
    parser.add_argument("--surface", default="default", help="Surface for promotion")
    parser.add_argument(
        "--policy-version",
        default=None,
        help="Explicit ranking policy version for evaluation (default: active policy for surface)",
    )
    parser.add_argument(
        "--train",
        action="store_true",
        help="Train distillation model after feature jobs complete",
    )
    parser.add_argument("--model-id", default="linear-distill-v1", help="Model ID for training")
    args = parser.parse_args(argv)

    ts = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    snapshot_ver = args.snapshot_ver or f"features-{ts}"

    print(f"[runner] snapshot_ver={snapshot_ver}")
    print(f"[runner] jobs={args.jobs}, dry_run={args.dry_run}, force={args.force}")

    conn = psycopg2.connect(args.db_url)
    try:
        # Idempotency guard.
        if not args.force and not args.dry_run and snapshot_exists(conn, snapshot_ver):
            print(
                f"[runner] snapshot '{snapshot_ver}' already exists — skipping. "
                "Pass --force to re-run."
            )
            return 0

        # Read the active feature set version from the DB so that snapshot
        # registration, contract loading, and entity_feature writes all agree.
        # This replaces the old hardcoded FEATURE_SET_VERSION = "v2" constant.
        feature_set_version = load_active_feature_set_version(conn)
        print(f"[runner] active feature_set_version={feature_set_version}")

        contract = load_feature_contract(conn)
        if not contract:
            print("[runner] ERROR: no feature_definitions found for the active feature_set.")
            print("         Run the entity-catalog Flyway migrations (V1+V6) first.")
            return 1

        print_contract(contract)

        # Pre-register the shared snapshot so FK constraints are satisfied
        # when child jobs write to entity_feature.
        if not args.dry_run:
            register_shared_snapshot(conn, snapshot_ver, feature_set_version)

        conn.close()

    finally:
        if not conn.closed:
            conn.close()

    run_graph = args.jobs in ("graph", "all")
    run_trend = args.jobs in ("trend", "all")
    errors: list[str] = []

    if run_graph:
        print("=" * 60)
        print("[runner] Running graph feature job ...")
        print("=" * 60)
        graph_argv = [
            f"--snapshot-ver={snapshot_ver}",
            f"--db-url={args.db_url}",
        ]
        if args.dry_run:
            graph_argv.append("--dry-run")
        rc = graph_job.main(graph_argv)
        if rc != 0:
            errors.append("graph feature job failed")

    if run_trend:
        print("=" * 60)
        print("[runner] Running trend feature job ...")
        print("=" * 60)
        trend_argv = [
            f"--snapshot-ver={snapshot_ver}",
            f"--db-url={args.db_url}",
            f"--window-days={args.window_days}",
        ]
        if args.dry_run:
            trend_argv.append("--dry-run")
        rc = trend_job.main(trend_argv)
        if rc != 0:
            errors.append("trend feature job failed")

    if errors:
        print(f"\n[runner] FAILED: {'; '.join(errors)}")
        return 1

    print(f"\n[runner] All jobs completed successfully. snapshot_ver={snapshot_ver}")

    # Evaluation step (runs before promotion to generate evaluation_report)
    if args.promote and args.promote != "bootstrap" and not args.dry_run:
        print("=" * 60)
        print(f"[runner] Running evaluation for snapshot_ver={snapshot_ver} ...")
        print("=" * 60)
        import evaluate_ranking as eval_mod

        eval_metrics = eval_mod.evaluate(
            db_url=args.db_url,
            snapshot_ver=snapshot_ver,
            surface=args.surface if args.surface != "default" else None,
            policy_version=args.policy_version,
        )
        if eval_metrics.get("entity_count", 0) == 0:
            print("[runner] WARNING: evaluation found no entities")

    # Optional training step (Track C: ONNX plumbing validation)
    if args.train and not args.dry_run:
        print("=" * 60)
        print(f"[runner] Training distillation model (model_id={args.model_id}) ...")
        print("=" * 60)
        import train_ranker as train_mod

        train_argv = [
            f"--snapshot-ver={snapshot_ver}",
            f"--db-url={args.db_url}",
            f"--model-id={args.model_id}",
        ]
        rc = train_mod.main(train_argv)
        if rc != 0:
            print("[runner] Training failed.")
        else:
            # Run shadow evaluation
            print("=" * 60)
            print("[runner] Running shadow evaluation ...")
            print("=" * 60)
            import evaluate_shadow as shadow_mod

            model_path = str(
                Path(__file__).resolve().parents[2]
                / "data" / "models" / f"{args.model_id}.onnx"
            )
            shadow_mod.evaluate_shadow(
                db_url=args.db_url,
                snapshot_ver=snapshot_ver,
                model_path=model_path,
                model_id=args.model_id,
            )

    # Optional promotion step
    if args.promote and not args.dry_run:
        print("=" * 60)
        print(f"[runner] Promoting snapshot (mode={args.promote}, surface={args.surface}) ...")
        print("=" * 60)
        import promote_feature_snapshot as promote_mod

        rc = promote_mod.promote(
            db_url=args.db_url,
            snapshot_ver=snapshot_ver,
            surface=args.surface,
            mode=args.promote,
        )
        if rc != 0:
            print("[runner] Promotion failed or blocked.")
            return rc

    return 0


if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
"""
TechPulse offline feature job orchestrator.

Runs graph and trend feature jobs in the order required by the active
feature_set contract, then registers a combined feature_snapshot version.

Idempotency:
  If --snapshot-ver is provided and a matching feature_snapshot row already
  exists, the run is skipped unless --force is passed.

Usage:
  python run_feature_jobs.py [options]

Options:
  --snapshot-ver VERSION  Explicit version label (default: auto-generated timestamp)
  --db-url URL            PostgreSQL connection URL
  --window-days N         Lookback window for trend calculation (default: 90)
  --dry-run               Compute features but skip all DB writes
  --force                 Re-run even if snapshot version already exists
  --jobs {graph,trend,all}  Which jobs to run (default: all)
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


def load_feature_contract(conn) -> list[dict]:
    """
    Load the active feature_set and its ordered feature_definitions.

    Returns a list of dicts with keys: feature_name, feature_order, data_type, owner.
    The list is sorted by feature_order ascending (the contract order).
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

        contract = load_feature_contract(conn)
        if not contract:
            print("[runner] ERROR: no feature_definitions found for the active feature_set.")
            print("         Run the entity-catalog Flyway migration (V1+V2) first.")
            return 1

        print_contract(contract)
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
    return 0


if __name__ == "__main__":
    sys.exit(main())

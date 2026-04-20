#!/usr/bin/env python3
"""
Promote a candidate feature snapshot to active serving.

Three modes control how aggressively the gate enforces evaluation:
  bootstrap  — Always promote. For first run when no eval baseline exists.
  warn       — Log regressions but still promote. For early alpha data.
  enforce    — Block promotion if evaluation fails or is missing.

Usage:
  python promote_feature_snapshot.py --snapshot-ver VERSION [--surface default] [--mode warn]
"""

from __future__ import annotations

import argparse
import os
import sys
from datetime import datetime, timezone

import psycopg2

DEFAULT_DB_URL = os.getenv("DATABASE_URL", "postgresql://techpulse:techpulse@localhost:5432/techpulse")

# Minimum metric thresholds for enforce mode.
METRIC_THRESHOLDS = {
    "coverage": 0.5,
    "confidence_coverage": 0.3,
}


def snapshot_exists(conn, snapshot_ver: str) -> bool:
    """Verify that the snapshot_ver exists in feature_snapshot."""
    with conn.cursor() as cur:
        cur.execute("SELECT 1 FROM feature_snapshot WHERE version = %s", (snapshot_ver,))
        return cur.fetchone() is not None


def find_evaluation_report(conn, snapshot_ver: str, surface: str) -> dict | None:
    """Find the most recent evaluation_report for this snapshot + surface."""
    with conn.cursor() as cur:
        cur.execute(
            """
            SELECT id, metrics
            FROM evaluation_report
            WHERE feature_snapshot_ver = %s
              AND (surface = %s OR surface IS NULL)
            ORDER BY created_at DESC
            LIMIT 1
            """,
            (snapshot_ver, surface),
        )
        row = cur.fetchone()
    if row:
        return {"id": row[0], "metrics": row[1]}
    return None


def check_thresholds(metrics: dict, strict: bool = False) -> list[str]:
    """Return list of threshold violations.

    When strict=True (enforce mode), missing required metrics are violations.
    """
    violations = []
    for metric, threshold in METRIC_THRESHOLDS.items():
        value = metrics.get(metric)
        if value is None:
            if strict:
                violations.append(f"{metric}=missing (required >= {threshold})")
        elif float(value) < threshold:
            violations.append(f"{metric}={value:.3f} < {threshold}")
    return violations


def do_promote(
    conn,
    snapshot_ver: str,
    surface: str,
    activated_by: str,
    evaluation_report_id: str | None = None,
) -> None:
    """UPSERT active_feature_snapshot for the given surface."""
    # Look up feature_set_version from the snapshot
    with conn.cursor() as cur:
        cur.execute(
            "SELECT feature_set_version FROM feature_snapshot WHERE version = %s",
            (snapshot_ver,),
        )
        row = cur.fetchone()
    if not row:
        raise RuntimeError(f"feature_snapshot '{snapshot_ver}' not found")
    feature_set_version = row[0]

    with conn.cursor() as cur:
        cur.execute(
            """
            INSERT INTO active_feature_snapshot
                (surface, snapshot_ver, feature_set_version, activated_at, activated_by, evaluation_report_id)
            VALUES (%s, %s, %s, %s, %s, %s)
            ON CONFLICT (surface) DO UPDATE SET
                snapshot_ver = EXCLUDED.snapshot_ver,
                feature_set_version = EXCLUDED.feature_set_version,
                activated_at = EXCLUDED.activated_at,
                activated_by = EXCLUDED.activated_by,
                evaluation_report_id = EXCLUDED.evaluation_report_id
            """,
            (
                surface,
                snapshot_ver,
                feature_set_version,
                datetime.now(timezone.utc),
                activated_by,
                evaluation_report_id,
            ),
        )
    conn.commit()
    print(f"[promote] activated snapshot_ver={snapshot_ver} for surface={surface} (by={activated_by})")


def promote(
    db_url: str,
    snapshot_ver: str,
    surface: str = "default",
    mode: str = "warn",
) -> int:
    """
    Main promotion logic.

    Returns 0 on success, 1 on blocked promotion (enforce mode).
    """
    conn = psycopg2.connect(db_url)
    try:
        if not snapshot_exists(conn, snapshot_ver):
            print(f"[promote] ERROR: snapshot_ver '{snapshot_ver}' not found in feature_snapshot")
            return 1

        if mode == "bootstrap":
            print(f"[promote] bootstrap mode — promoting without evaluation")
            do_promote(conn, snapshot_ver, surface, activated_by="bootstrap")
            return 0

        # Look for evaluation report
        report = find_evaluation_report(conn, snapshot_ver, surface)

        if not report:
            if mode == "enforce":
                print(f"[promote] BLOCKED: no evaluation_report for snapshot={snapshot_ver}, surface={surface}")
                return 1
            print(f"[promote] WARNING: no evaluation_report found; promoting anyway (mode={mode})")
            do_promote(conn, snapshot_ver, surface, activated_by=f"promote:{mode}")
            return 0

        # Check metric thresholds (strict in enforce mode: missing metrics fail)
        metrics = report["metrics"] if isinstance(report["metrics"], dict) else {}
        violations = check_thresholds(metrics, strict=(mode == "enforce"))

        if violations:
            if mode == "enforce":
                print(f"[promote] BLOCKED: metric threshold violations: {', '.join(violations)}")
                return 1
            print(f"[promote] WARNING: threshold violations: {', '.join(violations)}; promoting anyway (mode={mode})")

        do_promote(
            conn,
            snapshot_ver,
            surface,
            activated_by=f"promote:{mode}",
            evaluation_report_id=report["id"],
        )
        return 0

    finally:
        conn.close()


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Promote a feature snapshot to active serving")
    parser.add_argument("--snapshot-ver", required=True, help="Snapshot version to promote")
    parser.add_argument("--surface", default="default", help="Surface to promote for (default: 'default')")
    parser.add_argument(
        "--mode",
        choices=["bootstrap", "warn", "enforce"],
        default="warn",
        help="Promotion mode: bootstrap (always), warn (log+promote), enforce (block on failure)",
    )
    parser.add_argument("--db-url", default=DEFAULT_DB_URL)
    args = parser.parse_args(argv)

    return promote(
        db_url=args.db_url,
        snapshot_ver=args.snapshot_ver,
        surface=args.surface,
        mode=args.mode,
    )


if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
"""
Pipeline smoke test — verifies the full pipeline output on a live environment.

Run against alpha:
  python smoke_pipeline.py \
    --db-url "postgresql://techpulse:techpulse@192.168.10.133:30432/techpulse" \
    --gql-url "http://192.168.10.133:30080/graphql" \
    --surface trending_now

All assertions print PASS/FAIL; exits 1 if any fail.
"""

from __future__ import annotations

import argparse
import json
import os
import sys
import urllib.request
from urllib.error import URLError

import psycopg2

DEFAULT_DB_URL = os.getenv("DATABASE_URL", "postgresql://techpulse:techpulse@localhost:5432/techpulse")
DEFAULT_GQL_URL = os.getenv("GRAPHQL_URL", "http://localhost:30080/graphql")


# ---------------------------------------------------------------------------
# Assertion helpers
# ---------------------------------------------------------------------------

_results: list[tuple[str, bool, str]] = []


def check(name: str, condition: bool, detail: str = "") -> bool:
    status = "PASS" if condition else "FAIL"
    _results.append((name, condition, detail))
    print(f"  [{status}] {name}" + (f" — {detail}" if detail else ""))
    return condition


# ---------------------------------------------------------------------------
# DB assertions
# ---------------------------------------------------------------------------

def assert_entity_features(conn, surface: str) -> None:
    print("\n[entity_feature]")
    # Latest promoted snapshot for this surface
    with conn.cursor() as cur:
        cur.execute(
            "SELECT snapshot_ver, feature_set_version FROM active_feature_snapshot WHERE surface = %s",
            (surface,),
        )
        row = cur.fetchone()
    check("active_feature_snapshot row exists", row is not None,
          f"surface={surface}")
    if not row:
        return
    snapshot_ver, fsv = row

    check("feature_set_version is v2", fsv == "v2", f"got={fsv}")

    with conn.cursor() as cur:
        cur.execute(
            "SELECT COUNT(*) FROM entity_feature WHERE snapshot_ver = %s",
            (snapshot_ver,),
        )
        count = cur.fetchone()[0]
    check("entity_feature rows exist for promoted snapshot", count > 0,
          f"snapshot_ver={snapshot_ver}, rows={count}")

    with conn.cursor() as cur:
        cur.execute(
            "SELECT COUNT(DISTINCT tech_id) FROM entity_feature WHERE snapshot_ver = %s",
            (snapshot_ver,),
        )
        entity_count = cur.fetchone()[0]
    check("entity_feature covers meaningful corpus (>= 100 entities)", entity_count >= 100,
          f"entities={entity_count}")


def assert_evaluation_report(conn, surface: str) -> None:
    print("\n[evaluation_report]")
    with conn.cursor() as cur:
        cur.execute(
            """
            SELECT id, policy_version, metrics
            FROM evaluation_report
            WHERE surface = %s
            ORDER BY created_at DESC
            LIMIT 1
            """,
            (surface,),
        )
        row = cur.fetchone()
    check("evaluation_report exists for surface", row is not None, f"surface={surface}")
    if not row:
        return
    report_id, policy_version, metrics_json = row
    metrics = json.loads(metrics_json) if isinstance(metrics_json, str) else metrics_json

    check("evaluation_report has policy_version", bool(policy_version), f"policy={policy_version}")
    entity_count = metrics.get("entity_count", 0)
    check("evaluation entity_count > 0", entity_count > 0, f"entity_count={entity_count}")

    coverage = metrics.get("coverage", 0)
    check("coverage >= 0.5", coverage >= 0.5, f"coverage={coverage:.3f}")


def assert_active_feature_snapshot(conn, surface: str) -> None:
    print("\n[active_feature_snapshot]")
    with conn.cursor() as cur:
        cur.execute(
            """
            SELECT afs.snapshot_ver, afs.feature_set_version,
                   er.id AS eval_report_id, er.policy_version
            FROM active_feature_snapshot afs
            LEFT JOIN evaluation_report er
                   ON er.feature_snapshot_ver = afs.snapshot_ver
                  AND er.surface = afs.surface
            WHERE afs.surface = %s
            ORDER BY er.created_at DESC
            LIMIT 1
            """,
            (surface,),
        )
        row = cur.fetchone()
    if not row:
        check("active_feature_snapshot has row", False, f"surface={surface}")
        return
    snap_ver, fsv, eval_id, policy = row
    check("active snapshot links to an evaluation_report", eval_id is not None,
          f"snap={snap_ver}, report={eval_id}")
    check("active snapshot policy is set", bool(policy), f"policy={policy}")


# ---------------------------------------------------------------------------
# GraphQL assertion — trendingNow proxy for RankCandidates(surface=trending_now)
# ---------------------------------------------------------------------------

def graphql(url: str, query: str) -> dict:
    body = json.dumps({"query": query}).encode()
    req = urllib.request.Request(
        url,
        data=body,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=15) as resp:
            return json.loads(resp.read())
    except URLError as exc:
        return {"_error": str(exc)}


def assert_rank_candidates(gql_url: str, surface: str) -> None:
    print("\n[RankCandidates / GraphQL]")
    if surface == "trending_now":
        q = "{ trendingNow(limit: 10) { items { rank technology { id name } trendSummary { momentumScore } } schemaVersion { version } } }"
        resp = graphql(gql_url, q)
        check("GraphQL reachable", "_error" not in resp, resp.get("_error", ""))
        if "_error" in resp:
            return
        errors = resp.get("errors")
        check("no GraphQL errors", not errors, str(errors))
        items = (resp.get("data") or {}).get("trendingNow", {}).get("items", [])
        check("trendingNow returns >= 5 items", len(items) >= 5, f"got={len(items)}")
        # Verify ranks are 1-based and dense
        ranks = [i["rank"] for i in items]
        check("ranks are 1-based dense sequence", ranks == list(range(1, len(ranks) + 1)),
              f"ranks={ranks}")
        # schema version present
        sv = (resp.get("data") or {}).get("trendingNow", {}).get("schemaVersion", {})
        check("schemaVersion.version present", bool(sv.get("version")), f"sv={sv}")
    elif surface == "discover":
        q = '{ discoverTechnologies(input: { query: "python" }) { results { technology { id name } score } } }'
        resp = graphql(gql_url, q)
        check("GraphQL reachable", "_error" not in resp, resp.get("_error", ""))
        if "_error" in resp:
            return
        results = ((resp.get("data") or {}).get("discoverTechnologies") or {}).get("results", [])
        check("discoverTechnologies returns results", len(results) > 0, f"got={len(results)}")
    else:
        print(f"  [SKIP] No GraphQL assertion defined for surface={surface!r}")


# ---------------------------------------------------------------------------
# Entry point
# ---------------------------------------------------------------------------

def main() -> int:
    parser = argparse.ArgumentParser(description="Pipeline smoke test")
    parser.add_argument("--db-url", default=DEFAULT_DB_URL)
    parser.add_argument("--gql-url", default=DEFAULT_GQL_URL)
    parser.add_argument("--surface", default="trending_now",
                        help="Surface to verify (trending_now | discover | default)")
    args = parser.parse_args()

    print(f"Smoke test: db={args.db_url}  gql={args.gql_url}  surface={args.surface}")

    try:
        conn = psycopg2.connect(args.db_url)
    except Exception as exc:
        print(f"[FATAL] DB connection failed: {exc}")
        return 1

    try:
        assert_entity_features(conn, args.surface)
        assert_active_feature_snapshot(conn, args.surface)
        assert_evaluation_report(conn, args.surface)
    finally:
        conn.close()

    assert_rank_candidates(args.gql_url, args.surface)

    passed = sum(1 for _, ok, _ in _results if ok)
    failed = sum(1 for _, ok, _ in _results if not ok)
    print(f"\n{'=' * 50}")
    print(f"Results: {passed} passed, {failed} failed")
    return 0 if failed == 0 else 1


if __name__ == "__main__":
    sys.exit(main())

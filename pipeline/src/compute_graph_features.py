#!/usr/bin/env python3
"""
Offline graph feature computation for TechPulse.

Reads the tech_adjacency graph from Postgres, computes graph-based features
using NetworkX, and writes results to:
  - entity_feature table (normalized feature store)
  - tech_graph_feature table (backward-compat dual-write)
  - data/features/graph_features_{snapshot_ver}.parquet (versioned artifact)

Features computed:
  pagerank       - PageRank centrality (damping=0.85)
  bridge_score   - Normalized betweenness centrality (proxy for bridge nodes)
  community_size - Size of the Louvain community the node belongs to

Usage:
  python compute_graph_features.py [--snapshot-ver VERSION] [--db-url URL]
"""

from __future__ import annotations

import argparse
import os
import sys
from datetime import datetime, timezone
from pathlib import Path

import networkx as nx
import polars as pl
import psycopg2
from psycopg2.extras import execute_values

ROOT_DIR = Path(__file__).resolve().parents[2]
DEFAULT_DB_URL = os.getenv("DATABASE_URL", "postgresql://techpulse:techpulse@localhost:5432/techpulse")
FEATURES_DIR = ROOT_DIR / "data" / "features"

FEATURE_SET_VERSION = "v2"


def load_adjacency_graph(conn) -> nx.Graph:
    """Load tech_adjacency from Postgres into an undirected weighted graph."""
    with conn.cursor() as cur:
        cur.execute(
            """
            SELECT from_tech_id, to_tech_id, weight
            FROM tech_adjacency
            """
        )
        rows = cur.fetchall()

    g = nx.Graph()
    for from_id, to_id, weight in rows:
        if g.has_edge(from_id, to_id):
            g[from_id][to_id]["weight"] = max(g[from_id][to_id]["weight"], weight)
        else:
            g.add_edge(from_id, to_id, weight=float(weight))
    return g


def load_all_tech_ids(conn) -> list[str]:
    """Return all technology IDs (including isolated nodes with no graph edges)."""
    with conn.cursor() as cur:
        cur.execute("SELECT id FROM technology ORDER BY id")
        return [row[0] for row in cur.fetchall()]


def compute_louvain_communities(g: nx.Graph) -> dict[str, int]:
    """
    Partition the graph into communities using Louvain method.

    Returns a mapping of node -> community_size.
    """
    try:
        from networkx.algorithms.community import louvain_communities

        communities = louvain_communities(g, seed=42)
    except ImportError:
        from networkx.algorithms.community import greedy_modularity_communities

        communities = list(greedy_modularity_communities(g))

    node_to_size: dict[str, int] = {}
    for community in communities:
        size = len(community)
        for node in community:
            node_to_size[node] = size
    return node_to_size


def compute_features(g: nx.Graph, all_tech_ids: list[str]) -> pl.DataFrame:
    """
    Compute PageRank, bridge_score, and community_size for all technology nodes.

    Nodes not in the graph (isolated) receive zero for all graph features.
    All scores are normalized to [0, 1] so they are comparable across feature_sets.
    """
    # PageRank
    if len(g) == 0:
        pagerank: dict[str, float] = {}
    else:
        pagerank = nx.pagerank(g, alpha=0.85, weight="weight")

    # Betweenness centrality (bridge score)
    if len(g) < 2:
        betweenness: dict[str, float] = {}
    else:
        betweenness = nx.betweenness_centrality(g, normalized=True, weight="weight")

    # Louvain community partitioning
    community_sizes: dict[str, int] = {}
    if len(g) >= 2:
        community_sizes = compute_louvain_communities(g)

    # Normalize pagerank to [0, 1]
    max_pr = max(pagerank.values(), default=1.0) or 1.0

    rows = []
    for tech_id in all_tech_ids:
        rows.append(
            {
                "tech_id": tech_id,
                "pagerank": float(pagerank.get(tech_id, 0.0)) / max_pr,
                "bridge_score": float(betweenness.get(tech_id, 0.0)),
                "community_size": int(community_sizes.get(tech_id, 0)),
            }
        )

    return pl.DataFrame(rows)


def write_parquet(df: pl.DataFrame, snapshot_ver: str) -> Path:
    """Persist graph features to a versioned Parquet file."""
    FEATURES_DIR.mkdir(parents=True, exist_ok=True)
    out_path = FEATURES_DIR / f"graph_features_{snapshot_ver}.parquet"
    df.write_parquet(out_path)
    print(f"[graph] wrote {len(df)} rows -> {out_path}")
    return out_path


def write_entity_feature(conn, df: pl.DataFrame, snapshot_ver: str) -> int:
    """Write graph features to entity_feature table (normalized store)."""
    rows = []
    now = datetime.now(timezone.utc)

    for row in df.to_dicts():
        tech_id = row["tech_id"]
        for feat_name in ["pagerank", "bridge_score", "community_size"]:
            rows.append((
                tech_id,
                snapshot_ver,
                FEATURE_SET_VERSION,
                feat_name,
                "graph",
                float(row[feat_name]),
                1.0,  # graph features are deterministic — confidence always 1.0
                now,
            ))

    if not rows:
        return 0

    with conn.cursor() as cur:
        execute_values(
            cur,
            """
            INSERT INTO entity_feature
                (tech_id, snapshot_ver, feature_set_version, feature_name, source_key, value, confidence, computed_at)
            VALUES %s
            ON CONFLICT (tech_id, snapshot_ver, feature_set_version, feature_name, source_key)
            DO UPDATE SET
                value = EXCLUDED.value,
                confidence = EXCLUDED.confidence,
                computed_at = EXCLUDED.computed_at
            """,
            rows,
        )
    conn.commit()
    print(f"[graph] wrote {len(rows)} rows to entity_feature")
    return len(rows)


def upsert_tech_graph_feature(conn, df: pl.DataFrame, snapshot_ver: str, feature_set_ver: str) -> None:
    """Backward-compat: upsert computed graph features into tech_graph_feature."""
    records = [
        (
            row["tech_id"],
            snapshot_ver,
            feature_set_ver,
            row["pagerank"],
            row["bridge_score"],
            row["community_size"],
            datetime.now(timezone.utc),
        )
        for row in df.to_dicts()
    ]

    with conn.cursor() as cur:
        execute_values(
            cur,
            """
            INSERT INTO tech_graph_feature
                (tech_id, feature_snapshot_ver, feature_set_version,
                 pagerank, bridge_score, community_size, computed_at)
            VALUES %s
            ON CONFLICT (tech_id, feature_snapshot_ver)
            DO UPDATE SET
                pagerank       = EXCLUDED.pagerank,
                bridge_score   = EXCLUDED.bridge_score,
                community_size = EXCLUDED.community_size,
                computed_at    = EXCLUDED.computed_at
            """,
            records,
        )
    conn.commit()
    print(f"[graph] upserted {len(records)} rows into tech_graph_feature (backward-compat)")


def register_feature_snapshot(
    conn, snapshot_ver: str, feature_set_ver: str, snapshot_url: str
) -> None:
    """Register (or update) the feature_snapshot row for this run."""
    with conn.cursor() as cur:
        cur.execute(
            """
            INSERT INTO feature_snapshot (version, feature_set_version, snapshot_url, created_by)
            VALUES (%s, %s, %s, %s)
            ON CONFLICT (version) DO UPDATE
                SET snapshot_url = EXCLUDED.snapshot_url,
                    created_by = EXCLUDED.created_by
            """,
            (snapshot_ver, feature_set_ver, snapshot_url, "compute_graph_features"),
        )
    conn.commit()
    print(f"[graph] registered feature_snapshot version={snapshot_ver}")


def resolve_active_feature_set(conn) -> str:
    """Look up the currently active feature_set_version from the control plane."""
    with conn.cursor() as cur:
        cur.execute(
            """
            SELECT feature_set_version FROM active_feature_set
            ORDER BY updated_at DESC LIMIT 1
            """
        )
        row = cur.fetchone()
    if not row:
        raise RuntimeError("No active_feature_set configured. Run the catalog migration first.")
    return row[0]


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Compute offline graph features")
    parser.add_argument(
        "--snapshot-ver",
        default=None,
        help="Version string for this snapshot (default: graph-<timestamp>)",
    )
    parser.add_argument("--db-url", default=DEFAULT_DB_URL, help="PostgreSQL connection URL")
    parser.add_argument(
        "--dry-run",
        action="store_true",
        help="Compute but skip all DB writes (Parquet still written)",
    )
    args = parser.parse_args(argv)

    snapshot_ver = args.snapshot_ver or f"graph-{datetime.now(timezone.utc).strftime('%Y%m%dT%H%M%SZ')}"

    print(f"[graph] connecting to {args.db_url.split('@')[-1]} ...")
    conn = psycopg2.connect(args.db_url)

    try:
        feature_set_ver = resolve_active_feature_set(conn)
        print(f"[graph] active feature_set={feature_set_ver}")

        g = load_adjacency_graph(conn)
        all_ids = load_all_tech_ids(conn)
        print(f"[graph] graph: {g.number_of_nodes()} nodes, {g.number_of_edges()} edges; {len(all_ids)} total techs")

        df = compute_features(g, all_ids)

        out_path = write_parquet(df, snapshot_ver)

        if not args.dry_run:
            register_feature_snapshot(conn, snapshot_ver, FEATURE_SET_VERSION, str(out_path))
            write_entity_feature(conn, df, snapshot_ver)
            upsert_tech_graph_feature(conn, df, snapshot_ver, feature_set_ver)
        else:
            print("[graph] --dry-run: skipped DB writes")

        print(f"[graph] done. snapshot_ver={snapshot_ver}")
        return 0

    finally:
        conn.close()


if __name__ == "__main__":
    sys.exit(main())

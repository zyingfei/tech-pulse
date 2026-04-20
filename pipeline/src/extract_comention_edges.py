#!/usr/bin/env python3
"""Extract co-mention edges from Hacker News post titles.

Matches resolved entity names and aliases against HN titles.
When two or more entities appear in the same title, emit
commonly_mentioned_with edges.

Output: data/edges/comention_edges.parquet
"""

import os
import re
import sys
from collections import Counter
from itertools import combinations
from pathlib import Path

import polars as pl

ROOT_DIR = Path(__file__).resolve().parents[2]
DATA_DIR = ROOT_DIR / "data"

# Minimum co-mention count to emit an edge
MIN_COMENTION = 2

# Minimum entity name length to avoid false positives (e.g., "go", "c", "r")
MIN_NAME_LENGTH = 3

# Short names that are common English words — require case-sensitive match
CASE_SENSITIVE_NAMES = {
    "go", "rust", "swift", "dart", "ruby", "julia", "scala",
    "spring", "flask", "express", "next", "vue", "react",
    "kafka", "redis", "docker", "ansible", "terraform",
}


def _build_entity_patterns(snapshot_path: Path) -> list[tuple[re.Pattern, str]]:
    """Build regex patterns from entity names/aliases, returning (pattern, entity_id) pairs."""
    df = pl.read_parquet(snapshot_path)
    # Collect all (name, entity_id) pairs
    name_to_eid: dict[str, str] = {}

    for row in df.iter_rows(named=True):
        eid = row["entity_id"]
        display = row["display_name"]
        canonical = row["canonical_name"]

        # Prefer longer/more specific names
        for name in [display, canonical]:
            if name and len(name) >= MIN_NAME_LENGTH:
                name_to_eid.setdefault(name.lower(), eid)

        aliases = row.get("aliases") or []
        for alias in aliases:
            if alias and len(alias) >= MIN_NAME_LENGTH:
                name_to_eid.setdefault(alias.lower(), eid)

    # Build patterns sorted by length (longest first, to prefer specific matches)
    patterns: list[tuple[re.Pattern, str]] = []
    for name, eid in sorted(name_to_eid.items(), key=lambda x: -len(x[0])):
        escaped = re.escape(name)
        if name in CASE_SENSITIVE_NAMES:
            # Case-sensitive word boundary match
            pat = re.compile(rf"\b{escaped}\b")
        else:
            # Case-insensitive word boundary match
            pat = re.compile(rf"\b{escaped}\b", re.IGNORECASE)
        patterns.append((pat, eid))

    return patterns


def _find_entities_in_text(
    text: str, patterns: list[tuple[re.Pattern, str]]
) -> set[str]:
    """Find all entity IDs mentioned in the given text."""
    found: set[str] = set()
    for pat, eid in patterns:
        if pat.search(text):
            found.add(eid)
    return found


def main() -> int:
    snapshot_path = Path(os.getenv(
        "ENTITY_SNAPSHOT_PATH", str(DATA_DIR / "entity_snapshot.parquet")
    ))
    hn_path = Path(os.getenv(
        "HN_SIGNALS_PATH", str(DATA_DIR / "discussion_signals.parquet")
    ))
    output_path = Path(os.getenv(
        "OUTPUT_PATH", str(DATA_DIR / "edges" / "comention_edges.parquet")
    ))

    if not snapshot_path.exists():
        print(f"[comen] entity snapshot not found: {snapshot_path}", file=sys.stderr)
        return 1
    if not hn_path.exists():
        print(f"[comen] HN signals not found: {hn_path}", file=sys.stderr)
        return 1

    print("[comen] building entity patterns...")
    patterns = _build_entity_patterns(snapshot_path)
    print(f"[comen] {len(patterns)} entity patterns loaded")

    print("[comen] reading HN titles...")
    df_hn = pl.read_parquet(hn_path)
    n_posts = df_hn.shape[0]
    print(f"[comen] {n_posts} HN posts to scan")

    pair_counts: Counter[tuple[str, str]] = Counter()
    multi_mention_count = 0

    for i, row in enumerate(df_hn.iter_rows(named=True)):
        if i % 10000 == 0 and i > 0:
            print(f"  [{i}/{n_posts}] processed, {multi_mention_count} multi-mentions found...")

        title = row.get("title", "")
        if not title:
            continue

        found_entities = _find_entities_in_text(title, patterns)
        if len(found_entities) >= 2:
            multi_mention_count += 1
            for a, b in combinations(sorted(found_entities), 2):
                pair_counts[(a, b)] += 1

    print(f"[comen] {len(pair_counts)} unique co-mention pairs, {multi_mention_count} multi-mention titles")

    max_count = max(pair_counts.values()) if pair_counts else 1
    edges: list[dict] = []

    for (a, b), count in pair_counts.items():
        if count < MIN_COMENTION:
            continue
        weight = count / max_count  # Normalize to [0, 1]
        # Both directions for undirected relationship
        edges.append({
            "from_entity_id": a,
            "to_entity_id": b,
            "relation_type": "commonly_mentioned_with",
            "weight": round(weight, 4),
            "source": "hn",
        })
        edges.append({
            "from_entity_id": b,
            "to_entity_id": a,
            "relation_type": "commonly_mentioned_with",
            "weight": round(weight, 4),
            "source": "hn",
        })

    if not edges:
        print("[comen] no co-mention edges found after filtering")
        df_edges = pl.DataFrame({
            "from_entity_id": pl.Series([], dtype=pl.Utf8),
            "to_entity_id": pl.Series([], dtype=pl.Utf8),
            "relation_type": pl.Series([], dtype=pl.Utf8),
            "weight": pl.Series([], dtype=pl.Float64),
            "source": pl.Series([], dtype=pl.Utf8),
        })
    else:
        df_edges = pl.DataFrame(edges)
        df_edges = (
            df_edges.group_by(["from_entity_id", "to_entity_id", "relation_type"])
            .agg([
                pl.col("weight").max(),
                pl.col("source").first(),
            ])
        )

    output_path.parent.mkdir(parents=True, exist_ok=True)
    df_edges.write_parquet(output_path)
    print(f"[comen] ✅ {df_edges.shape[0]} co-mention edges → {output_path}")
    return 0


if __name__ == "__main__":
    sys.exit(main())

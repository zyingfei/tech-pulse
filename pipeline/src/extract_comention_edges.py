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


def _build_entity_patterns(
    snapshot_path: Path,
) -> tuple[re.Pattern | None, re.Pattern | None, dict[str, str]]:
    """Build two combined alternation patterns (case-sensitive + case-insensitive)
    and a lowercase-name → entity_id lookup dict.

    Using a single combined pattern reduces per-title regex calls from O(N) to O(1),
    giving ~N× speedup for large entity catalogs.
    """
    df = pl.read_parquet(snapshot_path)
    name_to_eid: dict[str, str] = {}

    for row in df.iter_rows(named=True):
        eid = row["entity_id"]
        for name in [row.get("display_name", ""), row.get("canonical_name", "")]:
            if name and len(name) >= MIN_NAME_LENGTH:
                name_to_eid.setdefault(name.lower(), eid)
        for alias in (row.get("aliases") or []):
            if alias and len(alias) >= MIN_NAME_LENGTH:
                name_to_eid.setdefault(alias.lower(), eid)

    # Split into case-sensitive and case-insensitive groups; longest alternatives first
    # so the regex engine tries more specific names before shorter prefixes.
    cs_names = sorted(
        (n for n in name_to_eid if n in CASE_SENSITIVE_NAMES), key=len, reverse=True
    )
    ci_names = sorted(
        (n for n in name_to_eid if n not in CASE_SENSITIVE_NAMES), key=len, reverse=True
    )

    cs_pat = (
        re.compile(r"\b(" + "|".join(re.escape(n) for n in cs_names) + r")\b")
        if cs_names
        else None
    )
    ci_pat = (
        re.compile(
            r"\b(" + "|".join(re.escape(n) for n in ci_names) + r")\b",
            re.IGNORECASE,
        )
        if ci_names
        else None
    )
    return cs_pat, ci_pat, name_to_eid


def _find_entities_in_text(
    text: str,
    cs_pat: re.Pattern | None,
    ci_pat: re.Pattern | None,
    name_to_eid: dict[str, str],
) -> set[str]:
    """Single-pass entity detection using combined alternation patterns."""
    found: set[str] = set()
    if cs_pat:
        for m in cs_pat.finditer(text):
            eid = name_to_eid.get(m.group(0).lower())
            if eid:
                found.add(eid)
    if ci_pat:
        for m in ci_pat.finditer(text):
            eid = name_to_eid.get(m.group(0).lower())
            if eid:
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
    cs_pat, ci_pat, name_to_eid = _build_entity_patterns(snapshot_path)
    n_patterns = len(name_to_eid)
    print(f"[comen] {n_patterns} entity names → 2 combined alternation patterns")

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

        found_entities = _find_entities_in_text(title, cs_pat, ci_pat, name_to_eid)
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

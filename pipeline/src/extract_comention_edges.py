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

MIN_COMENTION = 2
MIN_NAME_LENGTH = 3

CASE_SENSITIVE_NAMES = {
    "go", "rust", "swift", "dart", "ruby", "julia", "scala",
    "spring", "flask", "express", "next", "vue", "react",
    "kafka", "redis", "docker", "ansible", "terraform",
}


def _build_lookup(snapshot_path: Path) -> tuple[str, str, dict[str, str]]:
    """Return (cs_pattern_str, ci_pattern_str, lowercase_name→entity_id).

    Patterns use word-boundary alternation so Polars str.extract_all can
    run the regex in Rust over the entire column at once.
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

    # Longest-first so alternation tries more specific names first
    cs_names = sorted((n for n in name_to_eid if n in CASE_SENSITIVE_NAMES), key=len, reverse=True)
    ci_names = sorted((n for n in name_to_eid if n not in CASE_SENSITIVE_NAMES), key=len, reverse=True)

    cs_pat = r"\b(" + "|".join(re.escape(n) for n in cs_names) + r")\b" if cs_names else None
    ci_pat = r"(?i)\b(" + "|".join(re.escape(n) for n in ci_names) + r")\b" if ci_names else None
    return cs_pat, ci_pat, name_to_eid


def _extract_entity_lists(df: pl.DataFrame, cs_pat: str | None, ci_pat: str | None, name_to_eid: dict[str, str]) -> pl.DataFrame:
    """Return df with an 'entities' List[Utf8] column — fully vectorized in Rust."""
    name_eid_df = pl.DataFrame(
        {"name_lower": list(name_to_eid.keys()), "entity_id": list(name_to_eid.values())}
    )

    def _matches_to_eids(titles: pl.Series, pattern: str) -> pl.DataFrame:
        """extract_all → explode → join → re-group: all in Polars/Rust."""
        return (
            pl.DataFrame({"title": titles})
            .with_row_index("_row")
            .with_columns(
                pl.col("title").str.extract_all(pattern).alias("matches")
            )
            .explode("matches")
            .filter(pl.col("matches").is_not_null())
            .with_columns(pl.col("matches").str.to_lowercase().alias("name_lower"))
            .join(name_eid_df, on="name_lower", how="inner")
            .group_by("_row")
            .agg(pl.col("entity_id").unique())
        )

    titles = df["title"].fill_null("")

    frames = []
    if cs_pat:
        frames.append(_matches_to_eids(titles, cs_pat))
    if ci_pat:
        frames.append(_matches_to_eids(titles, ci_pat))

    if not frames:
        return df.with_columns(pl.lit(None).cast(pl.List(pl.Utf8)).alias("entities"))

    # Merge entity lists from both passes
    combined = frames[0]
    for other in frames[1:]:
        combined = (
            combined.join(other, on="_row", how="outer", suffix="_b")
            .with_columns(
                pl.concat_list(
                    pl.col("entity_id").fill_null([]),
                    pl.col("entity_id_b").fill_null([]),
                ).list.unique().alias("entity_id")
            )
            .drop("entity_id_b")
        )

    # Attach back to original row index
    df_indexed = df.with_row_index("_row")
    return (
        df_indexed
        .join(combined, on="_row", how="left")
        .rename({"entity_id": "entities"})
        .drop("_row")
    )


def main() -> int:
    snapshot_path = Path(os.getenv("ENTITY_SNAPSHOT_PATH", str(DATA_DIR / "entity_snapshot.parquet")))
    hn_path = Path(os.getenv("HN_SIGNALS_PATH", str(DATA_DIR / "discussion_signals.parquet")))
    output_path = Path(os.getenv("OUTPUT_PATH", str(DATA_DIR / "edges" / "comention_edges.parquet")))

    if not snapshot_path.exists():
        print(f"[comen] entity snapshot not found: {snapshot_path}", file=sys.stderr)
        return 1
    if not hn_path.exists():
        print(f"[comen] HN signals not found: {hn_path}", file=sys.stderr)
        return 1

    print("[comen] building entity lookup...")
    cs_pat, ci_pat, name_to_eid = _build_lookup(snapshot_path)
    print(f"[comen] {len(name_to_eid)} entity names")

    print("[comen] reading HN titles...")
    df_hn = pl.read_parquet(hn_path).select(["title"]).filter(pl.col("title").is_not_null())
    print(f"[comen] {len(df_hn)} HN posts — extracting entity matches (vectorized)...")

    df_hn = _extract_entity_lists(df_hn, cs_pat, ci_pat, name_to_eid)

    # Only rows with 2+ distinct entities need pair generation
    df_multi = df_hn.filter(pl.col("entities").list.len() >= 2)
    print(f"[comen] {len(df_multi)} multi-entity titles — generating pairs...")

    pair_counts: Counter[tuple[str, str]] = Counter()
    for row in df_multi.iter_rows(named=True):
        entities = sorted(set(row["entities"]))
        for a, b in combinations(entities, 2):
            pair_counts[(a, b)] += 1

    print(f"[comen] {len(pair_counts)} unique co-mention pairs")

    if not pair_counts:
        print("[comen] no co-mention edges found after filtering")
        df_edges = pl.DataFrame({
            "from_entity_id": pl.Series([], dtype=pl.Utf8),
            "to_entity_id": pl.Series([], dtype=pl.Utf8),
            "relation_type": pl.Series([], dtype=pl.Utf8),
            "weight": pl.Series([], dtype=pl.Float64),
            "source": pl.Series([], dtype=pl.Utf8),
        })
    else:
        max_count = max(pair_counts.values())
        rows = []
        for (a, b), count in pair_counts.items():
            if count < MIN_COMENTION:
                continue
            w = round(count / max_count, 4)
            rows += [
                {"from_entity_id": a, "to_entity_id": b, "relation_type": "commonly_mentioned_with", "weight": w, "source": "hn"},
                {"from_entity_id": b, "to_entity_id": a, "relation_type": "commonly_mentioned_with", "weight": w, "source": "hn"},
            ]
        df_edges = pl.DataFrame(rows) if rows else pl.DataFrame({
            "from_entity_id": pl.Series([], dtype=pl.Utf8),
            "to_entity_id": pl.Series([], dtype=pl.Utf8),
            "relation_type": pl.Series([], dtype=pl.Utf8),
            "weight": pl.Series([], dtype=pl.Float64),
            "source": pl.Series([], dtype=pl.Utf8),
        })

    output_path.parent.mkdir(parents=True, exist_ok=True)
    df_edges.write_parquet(output_path)
    print(f"[comen] ✅ {len(df_edges)} co-mention edges → {output_path}")
    return 0


if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
"""Extract co-occurrence edges from Stack Overflow Developer Survey.

Re-processes the raw survey CSV to find technologies used together by
the same respondent, producing used_with edges.

Output: data/edges/cooccurrence_edges.parquet
"""

import io
import os
import sys
import zipfile
from collections import Counter
from itertools import combinations
from pathlib import Path

import polars as pl
from utils import download_with_cache

ROOT_DIR = Path(__file__).resolve().parents[2]
DATA_DIR = ROOT_DIR / "data"

SURVEY_URL = "https://survey.stackoverflow.co/datasets/stack-overflow-developer-survey-2024.zip"

# Technology columns to extract co-occurrence from
TECH_COLUMNS = [
    "LanguageHaveWorkedWith",
    "DatabaseHaveWorkedWith",
    "PlatformHaveWorkedWith",
    "WebframeHaveWorkedWith",
]

# Minimum co-occurrence count to emit an edge (noise filter)
MIN_COOCCURRENCE = 3


def _name_variants(name: str) -> set[str]:
    """Return all lookup keys that should map to this name.

    Extends the raw lowercased form with punctuation-tolerant variants so
    that "Argo CD" (with space), "argo-cd", and "ArgoCD" all match the
    same entity.  Without these variants curated entries with hyphenated
    canonical names never match HN / survey free-text.
    """
    if not name:
        return set()
    lower = name.strip().lower()
    out = {lower}
    # Replace hyphens with spaces → "argo-cd" → "argo cd"
    if "-" in lower:
        out.add(lower.replace("-", " "))
    # Replace underscores
    if "_" in lower:
        out.add(lower.replace("_", " "))
    # Collapse internal whitespace and also emit the whitespace-stripped form
    stripped_spaces = "".join(lower.split())
    if stripped_spaces != lower:
        out.add(stripped_spaces)
    # Also strip hyphens entirely for prose text (e.g. "Argo CD" → "argocd")
    no_punct = "".join(c for c in lower if c.isalnum() or c == " ")
    if no_punct != lower:
        out.add(no_punct)
    no_space_no_punct = "".join(c for c in lower if c.isalnum())
    if no_space_no_punct:
        out.add(no_space_no_punct)
    return {v for v in out if v}


def _build_entity_lookup(snapshot_path: Path) -> dict[str, str]:
    """Build a punctuation-tolerant name → entity_id lookup from entity snapshot.

    Each entity contributes multiple variants (lowercased display, canonical,
    aliases, plus hyphen-stripped and space-stripped equivalents).  When two
    entities claim the same variant the earlier-scanned one wins; this is
    OK because entity_snapshot is ordered by popularity via resolve_entities.
    """
    lookup: dict[str, str] = {}
    df = pl.read_parquet(snapshot_path)
    for row in df.iter_rows(named=True):
        eid = row["entity_id"]
        for base in (row["canonical_name"], row["display_name"], *(row.get("aliases") or [])):
            for variant in _name_variants(base):
                lookup.setdefault(variant, eid)
    return lookup


def _load_survey_csv() -> pl.DataFrame:
    """Download and extract the SO Survey CSV."""
    print("[cooc] downloading SO Survey 2024...")
    zip_content = download_with_cache(SURVEY_URL)
    z = zipfile.ZipFile(io.BytesIO(zip_content))
    csv_filename = next(
        (f for f in z.namelist() if f.endswith("survey_results_public.csv")),
        None,
    )
    if not csv_filename:
        raise RuntimeError("survey_results_public.csv not found in ZIP")

    print(f"[cooc] extracting {csv_filename}...")
    csv_data = z.read(csv_filename)
    return pl.read_csv(io.BytesIO(csv_data), infer_schema_length=5000, ignore_errors=True)


def main() -> int:
    snapshot_path = Path(os.getenv(
        "ENTITY_SNAPSHOT_PATH", str(DATA_DIR / "entity_snapshot.parquet")
    ))
    output_path = Path(os.getenv(
        "OUTPUT_PATH", str(DATA_DIR / "edges" / "cooccurrence_edges.parquet")
    ))

    if not snapshot_path.exists():
        print(f"[cooc] entity snapshot not found: {snapshot_path}", file=sys.stderr)
        return 1

    print("[cooc] building entity lookup...")
    lookup = _build_entity_lookup(snapshot_path)
    print(f"[cooc] {len(lookup)} name→entity mappings loaded")

    df = _load_survey_csv()
    print(f"[cooc] survey shape: {df.shape}")

    available_cols = [c for c in TECH_COLUMNS if c in df.columns]
    if not available_cols:
        print("[cooc] no technology columns found", file=sys.stderr)
        return 1

    print(f"[cooc] using columns: {available_cols}")

    # Count co-occurrences per respondent across ALL tech columns
    pair_counts: Counter[tuple[str, str]] = Counter()
    n_respondents = df.shape[0]

    for i, row in enumerate(df.iter_rows(named=True)):
        if i % 10000 == 0 and i > 0:
            print(f"  [{i}/{n_respondents}] processed...")

        # Collect all technology *entity_ids* this respondent uses.  Generate
        # variants per survey value so "Argo CD" (space) matches the
        # "argocd" / "argo-cd" aliased entity.
        eids: set[str] = set()
        for col in available_cols:
            val = row.get(col)
            if not (val and isinstance(val, str)):
                continue
            for tech in val.split(";"):
                tech = tech.strip()
                if not tech:
                    continue
                for variant in _name_variants(tech):
                    eid = lookup.get(variant)
                    if eid:
                        eids.add(eid)
                        break  # one variant is enough per raw value

        # Count all pairs (sorted to avoid duplicates)
        for a, b in combinations(sorted(eids), 2):
            pair_counts[(a, b)] += 1

    print(f"[cooc] {len(pair_counts)} unique technology pairs found")

    # Pairs are already entity-id keyed; filter and emit edges.
    max_count = max(pair_counts.values()) if pair_counts else 1
    edges: list[dict] = []

    for (eid_a, eid_b), count in pair_counts.items():
        if count < MIN_COOCCURRENCE or eid_a == eid_b:
            continue
        weight = count / max_count  # Normalize to [0, 1]
        # Emit both directions for undirected relationship
        edges.append({
            "from_entity_id": eid_a,
            "to_entity_id": eid_b,
            "relation_type": "used_with",
            "weight": round(weight, 4),
            "source": "so_survey",
        })
        edges.append({
            "from_entity_id": eid_b,
            "to_entity_id": eid_a,
            "relation_type": "used_with",
            "weight": round(weight, 4),
            "source": "so_survey",
        })

    if not edges:
        print("[cooc] no co-occurrence edges found after filtering")
        df_edges = pl.DataFrame({
            "from_entity_id": pl.Series([], dtype=pl.Utf8),
            "to_entity_id": pl.Series([], dtype=pl.Utf8),
            "relation_type": pl.Series([], dtype=pl.Utf8),
            "weight": pl.Series([], dtype=pl.Float64),
            "source": pl.Series([], dtype=pl.Utf8),
        })
    else:
        df_edges = pl.DataFrame(edges)
        # Deduplicate: keep highest weight per (from, to, relation_type)
        df_edges = (
            df_edges.group_by(["from_entity_id", "to_entity_id", "relation_type"])
            .agg([
                pl.col("weight").max(),
                pl.col("source").first(),
            ])
        )

    output_path.parent.mkdir(parents=True, exist_ok=True)
    df_edges.write_parquet(output_path)
    print(f"[cooc] ✅ {df_edges.shape[0]} co-occurrence edges → {output_path}")
    return 0


if __name__ == "__main__":
    sys.exit(main())

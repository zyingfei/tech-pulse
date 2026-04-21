#!/usr/bin/env python3
"""
Ingest curated essential entities from data/seeds/curated_entities.yaml.

These are technology entities Wikidata's P277/P178/P1324 filter excludes
(specifications, standards bodies, CNCF-adjacent tools without the right
Wikidata property shape).  They participate in entity resolution alongside
Wikidata — if Wikidata also carries the entity, Splink merges them on the
normalized_name / alias match.

Schema of the output parquet (mirrors the minimum columns Wikidata produces
so resolve_entities.normalize_curated() can lift them into the same shape):

  canonical_name  text  — slug, used as source_entity_id
  display_name    text  — human-facing name
  description     text
  type            text  — our category tag
  aliases         text  — pipe-separated alias list
"""

from __future__ import annotations

import os
import sys
from pathlib import Path

import polars as pl
import yaml

ROOT_DIR = Path(__file__).resolve().parents[2]
# Seed file lives under pipeline/seeds/ so it ships inside the container
# image.  (An earlier draft put it under data/seeds/ but /app/data is
# a PVC mount in the K8s deployment that masks any in-image contents.)
SEED_FILE = Path(__file__).resolve().parents[1] / "seeds" / "curated_entities.yaml"
OUTPUT_PATH = Path(os.getenv("OUTPUT_PATH", "data/curated_entities.parquet"))


def load_seed_file(path: Path) -> list[dict]:
    """Read curated_entities.yaml into a list of entity dicts."""
    if not path.exists():
        print(f"[curated] seed file missing: {path} — writing empty parquet")
        return []
    with open(path) as f:
        data = yaml.safe_load(f) or []
    if not isinstance(data, list):
        raise ValueError(f"Expected a list at top level of {path}, got {type(data)}")
    return data


def normalize_entries(entries: list[dict]) -> list[dict]:
    """Validate + coerce each entry into the output schema.

    Skips entries missing required fields (canonical_name, display_name).
    """
    rows: list[dict] = []
    for i, entry in enumerate(entries):
        canonical = (entry.get("canonical_name") or "").strip()
        display = (entry.get("display_name") or "").strip()
        if not canonical or not display:
            print(
                f"[curated] entry #{i} skipped — missing canonical_name or display_name: {entry}",
                file=sys.stderr,
            )
            continue
        aliases = entry.get("aliases") or []
        if not isinstance(aliases, list):
            aliases = []
        rows.append(
            {
                "canonical_name": canonical,
                "display_name": display,
                "description": (entry.get("description") or "").strip(),
                "type": (entry.get("type") or "").strip(),
                "aliases": "|".join(str(a).strip() for a in aliases if str(a).strip()),
                "homepage_url": (entry.get("homepage_url") or "").strip(),
                "repository_url": (entry.get("repository_url") or "").strip(),
            }
        )
    return rows


def main() -> int:
    entries = load_seed_file(SEED_FILE)
    rows = normalize_entries(entries)

    if not rows:
        # Write an empty-schema parquet so downstream loaders don't NPE on
        # missing-file branches; collect_source_frames checks existence.
        empty = pl.DataFrame(
            schema={
                "canonical_name": pl.String,
                "display_name": pl.String,
                "description": pl.String,
                "type": pl.String,
                "aliases": pl.String,
                "homepage_url": pl.String,
                "repository_url": pl.String,
            }
        )
        OUTPUT_PATH.parent.mkdir(parents=True, exist_ok=True)
        empty.write_parquet(OUTPUT_PATH)
        print(f"[curated] wrote empty parquet → {OUTPUT_PATH}")
        return 0

    df = pl.DataFrame(rows)
    OUTPUT_PATH.parent.mkdir(parents=True, exist_ok=True)
    df.write_parquet(OUTPUT_PATH)
    print(f"[curated] wrote {df.shape[0]} curated entities → {OUTPUT_PATH}")
    print(df)
    return 0


if __name__ == "__main__":
    sys.exit(main())

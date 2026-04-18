#!/usr/bin/env python3
"""
Ingest GitHub technology dataset from HuggingFace and output technologies.parquet.

This script downloads a dataset of GitHub repositories/metadata and transforms it
into a canonical technology seed format suitable for loading into the TechPulse
entity catalog.

It aggregates individual repo records into unique technology entities by language,
computing popularity metrics (total stars, repo count) for each.

The actual dataset name and field mapping can be configured via environment
variables or by editing the CONFIG below.

References:
- HuggingFace datasets: https://huggingface.co/docs/datasets/
- Polars: https://docs.pola.rs/
"""

import os
import sys
import polars as pl
from datasets import load_dataset
from pathlib import Path

# Configuration
# These can be overridden via environment variables.
CONFIG = {
    "dataset_name": os.getenv("GITHUB_DATASET", "ibragim-bad/github-repos-metadata-40M"),
    "split": os.getenv("DATASET_SPLIT", "full"),
    "output_path": os.getenv("OUTPUT_PATH", "data/technologies.parquet"),
    # How many rows to stream before stopping (0 = all).
    # The 40M dataset is massive; for seeding we only need a representative sample.
    "max_rows": int(os.getenv("MAX_ROWS", "500000")),
}


def build_technology_seed(df: pl.DataFrame) -> pl.DataFrame:
    """Aggregate raw repo records into unique technology entities.

    Groups repos by programming language, computing popularity metrics
    and deriving the canonical schema expected by the Entity Catalog.
    """
    # Drop rows with no language (they can't seed a technology entity)
    df = df.filter(pl.col("language").is_not_null() & (pl.col("language") != ""))

    # Aggregate by language to produce one row per technology
    tech_df = df.group_by("language").agg(
        pl.col("watchers_count").sum().alias("total_stars"),
        pl.len().alias("repo_count"),
        pl.col("description").drop_nulls().first().alias("sample_description"),
        pl.col("created_at").drop_nulls().min().alias("first_seen_raw"),
    )

    # Build canonical schema
    tech_df = tech_df.with_columns(
        # canonical_name: lowercase language name
        pl.col("language").str.to_lowercase().alias("canonical_name"),
        # display_name: original casing
        pl.col("language").alias("display_name"),
        # description: a generated description
        (
            pl.lit("Programming language used in ")
            + pl.col("repo_count").cast(pl.Utf8)
            + pl.lit(" GitHub repositories with ")
            + pl.col("total_stars").cast(pl.Int64).cast(pl.Utf8)
            + pl.lit(" total stars.")
        ).alias("description"),
        # type: always 'language' for this source
        pl.lit("language").alias("type"),
    )

    # Handle first_seen: try to parse created_at if present
    if "first_seen_raw" in tech_df.columns:
        tech_df = tech_df.with_columns(
            pl.col("first_seen_raw").cast(pl.Date, strict=False).alias("first_seen")
        )
    else:
        tech_df = tech_df.with_columns(
            pl.lit(None).cast(pl.Date).alias("first_seen")
        )

    # Select final columns in canonical order + extras
    result = tech_df.select([
        "canonical_name",
        "display_name",
        "description",
        "type",
        "first_seen",
        "total_stars",
        "repo_count",
    ]).sort("total_stars", descending=True)

    return result


def main() -> int:
    dataset_name = CONFIG["dataset_name"]
    split = CONFIG["split"]
    output_path = Path(CONFIG["output_path"])
    max_rows = CONFIG["max_rows"]

    print(f"Loading dataset: {dataset_name} [split={split}]")

    try:
        if max_rows > 0:
            # Use streaming to avoid downloading the entire 40M dataset
            print(f"Streaming mode: sampling up to {max_rows:,} rows...")
            dataset = load_dataset(dataset_name, split=split, streaming=True)
            rows = []
            for i, row in enumerate(dataset):
                if i >= max_rows:
                    break
                rows.append(row)
            print(f"Streamed {len(rows):,} rows")
            df = pl.DataFrame(rows)
        else:
            dataset = load_dataset(dataset_name, split=split)
            print(f"Dataset loaded: {len(dataset)} records")
            if hasattr(dataset, "_data") and hasattr(dataset._data, "table"):
                df = pl.from_arrow(dataset._data.table)
            else:
                df = pl.from_pandas(dataset.to_pandas())
    except Exception as e:
        print(f"ERROR: Failed to load dataset '{dataset_name}': {e}", file=sys.stderr)
        print("Hint: Set GITHUB_DATASET env var to a valid HuggingFace dataset name.", file=sys.stderr)
        return 1

    print(f"Raw shape: {df.shape}")
    print(f"Columns: {df.columns}")

    # Build technology seed from raw repo data
    tech_df = build_technology_seed(df)

    print(f"Technology seed shape: {tech_df.shape}")
    print(f"Output schema: {tech_df.schema}")
    print(f"\nTop 10 technologies by stars:")
    print(tech_df.head(10))

    # Ensure output directory exists
    output_path.parent.mkdir(parents=True, exist_ok=True)

    # Write parquet
    tech_df.write_parquet(output_path)
    print(f"\n✅  Written: {output_path} ({output_path.stat().st_size / 1024:.1f} KB)")

    return 0


if __name__ == "__main__":
    rc = main()
    # Force-exit to avoid PyGILState_Release race condition from
    # HuggingFace datasets streaming background threads during shutdown.
    os._exit(rc)

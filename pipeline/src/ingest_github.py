#!/usr/bin/env python3
"""
Ingest GitHub technology dataset from HuggingFace and output technologies.parquet.

This script downloads a dataset of GitHub repositories/metadata and transforms it
into a canonical technology seed format suitable for loading into the TechPulse
entity catalog.

The actual dataset name and field mapping can be configured via environment
variables or by editing the CONFIG below.

References:
- HuggingFace datasets: https://huggingface.co/docs/datasets/
- Polars: https://pola-rs.github.io/polars/py-polars/html/
"""

import os
import sys
import polars as pl
from datasets import load_dataset
from pathlib import Path

# Configuration
# These can be overridden via environment variables.
CONFIG = {
    "dataset_name": os.getenv("GITHUB_DATASET", "czenken/github-tech-dataset"),
    "split": os.getenv("DATASET_SPLIT", "train"),
    "output_path": os.getenv("OUTPUT_PATH", "data/technologies.parquet"),
    # Column mapping: source column name -> target canonical field
    "column_map": {
        "canonical_name": None,   # Derived if not present
        "display_name": "name",
        "description": "description",
        "type": "language",       # maps language -> type
        "first_seen": "created_at",
    },
}


def derive_canonical_name(df: pl.DataFrame) -> pl.Expression:
    """Create canonical_name from available columns."""
    if "canonical_name" in df.columns:
        return pl.col("canonical_name")
    if "full_name" in df.columns:
        # e.g., "facebook/react" -> "react"
        return pl.col("full_name").str.split("/").list.last().str.to_lowercase()
    if "name" in df.columns:
        return pl.col("name").str.to_lowercase()
    # Fallback: empty string
    return pl.lit("unknown").alias("canonical_name")


def derive_display_name(df: pl.DataFrame) -> pl.Expression:
    """Create display_name if missing."""
    if "display_name" in df.columns:
        return pl.col("display_name")
    if "name" in df.columns:
        return pl.col("name")
    return pl.col("canonical_name").str.title()


def derive_type(df: pl.DataFrame) -> pl.Expression:
    """Map programming language to technology type."""
    if "type" in df.columns:
        return pl.col("type")
    if "language" in df.columns:
        # Coerce language to lowercase as type
        return pl.col("language").str.to_lowercase()
    return pl.lit("tool").alias("type")


def derive_first_seen(df: pl.DataFrame) -> pl.Expression:
    """Extract first_seen date."""
    if "first_seen" in df.columns:
        return pl.col("first_seen").cast(pl.Date)
    if "created_at" in df.columns:
        # Could be timestamp or string; try cast to Date
        return pl.col("created_at").cast(pl.Date)
    return pl.lit(None).cast(pl.Date).alias("first_seen")


def transform_dataframe(df: pl.DataFrame) -> pl.DataFrame:
    """Apply schema transformations to match technology entity model."""
    # Canonical name (required, unique)
    df = df.with_columns(derive_canonical_name(df).alias("canonical_name"))

    # Display name (human-readable)
    df = df.with_columns(derive_display_name(df).alias("display_name"))

    # Description (optional)
    if "description" not in df.columns:
        df = df.with_columns(pl.lit("").alias("description"))
    else:
        df = df.with_columns(pl.col("description").fill_null(""))

    # Type (language/framework/tool/database/platform/library/protocol)
    df = df.with_columns(derive_type(df).alias("type"))

    # First seen date
    df = df.with_columns(derive_first_seen(df).alias("first_seen"))

    # Keep only required columns (plus any extras that downstream may use)
    required_cols = ["canonical_name", "display_name", "description", "type", "first_seen"]
    # Preserve any additional columns that may be useful downstream (e.g., stars, homepage, topics)
    # but ensure required ones come first
    existing = [c for c in required_cols if c in df.columns]
    extra = [c for c in df.columns if c not in existing]
    df = df.select(existing + extra)

    return df


def main() -> int:
    dataset_name = CONFIG["dataset_name"]
    split = CONFIG["split"]
    output_path = Path(CONFIG["output_path"])

    print(f"Loading dataset: {dataset_name} [split={split}]")
    try:
        dataset = load_dataset(dataset_name, split=split)
    except Exception as e:
        print(f"ERROR: Failed to load dataset '{dataset_name}': {e}", file=sys.stderr)
        print("Hint: Set GITHUB_DATASET env var to a valid HuggingFace dataset name.", file=sys.stderr)
        return 1

    print(f"Dataset loaded: {len(dataset)} records")
    print(f"Columns: {dataset.column_names}")

    # Convert to Polars DataFrame
    # Use Arrow table for zero-copy if available
    if hasattr(dataset, "_data") and hasattr(dataset._data, "table"):
        df = pl.from_arrow(dataset._data.table)
    else:
        # Fallback: convert via pandas (slower)
        df = pl.from_pandas(dataset.to_pandas())

    print(f"Initial shape: {df.shape}")

    # Transform
    df = transform_dataframe(df)

    print(f"Transformed shape: {df.shape}")
    print(f"Output schema: {df.schema}")

    # Ensure output directory exists
    output_path.parent.mkdir(parents=True, exist_ok=True)

    # Write parquet
    df.write_parquet(output_path)
    print(f"✅  Written: {output_path} ({output_path.stat().st_size / 1024 / 1024:.2f} MB)")

    return 0


if __name__ == "__main__":
    sys.exit(main())

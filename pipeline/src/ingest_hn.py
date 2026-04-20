#!/usr/bin/env python3
"""
Ingest Hacker News posts from HuggingFace and output discussion_signals.parquet.
"""

import os
import sys
import polars as pl
from datasets import load_dataset
from pathlib import Path

# Configuration
CONFIG = {
    "dataset_name": os.getenv("HN_DATASET", "julien040/hacker-news-posts"),
    "split": "train",
    "output_path": os.getenv("OUTPUT_PATH", "data/discussion_signals.parquet"),
    "max_rows": int(os.getenv("MAX_ROWS", "100000")),
}

def main() -> int:
    dataset_name = CONFIG["dataset_name"]
    output_path = Path(CONFIG["output_path"])
    max_rows = CONFIG["max_rows"]

    print(f"Loading HN dataset: {dataset_name}")
    try:
        # Using streaming to handle potentially large datasets
        dataset = load_dataset(dataset_name, split=CONFIG["split"], streaming=True)
        rows = []
        for i, row in enumerate(dataset):
            if max_rows > 0 and i >= max_rows:
                break
            rows.append(row)
        df = pl.DataFrame(rows)
    except Exception as e:
        print(f"ERROR: Failed to load dataset '{dataset_name}': {e}", file=sys.stderr)
        return 1

    print(f"Raw shape: {df.shape}")

    # Standardize columns
    # julien040 schema: id, title, url, score, time, comments, author
    df = df.select([
        pl.col("id").cast(pl.Int64),
        pl.col("title"),
        pl.col("score").cast(pl.Int64),
        pl.col("time").alias("timestamp"),
        pl.col("comments").alias("comment_count").cast(pl.Int64),
    ])

    # Convert timestamp to date
    df = df.with_columns(
        pl.from_epoch("timestamp").cast(pl.Date).alias("date")
    )

    print(f"Processed shape: {df.shape}")
    print(df.head(5))

    output_path.parent.mkdir(parents=True, exist_ok=True)
    df.write_parquet(output_path)
    print(f"✅  Written: {output_path}")

    return 0

if __name__ == "__main__":
    # Use os._exit to avoid the HF streaming thread teardown race
    rc = main()
    os._exit(rc)

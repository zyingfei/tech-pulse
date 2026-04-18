#!/usr/bin/env python3
"""
Ingest Stack Overflow Developer Survey 2024 results.

Downloads the official survey ZIP, extracts technology usage counts
across languages, databases, platforms, and web frameworks, then
writes a consolidated survey_signals.parquet.
"""

import os
import sys
import polars as pl
import zipfile
import io
from pathlib import Path
from utils import download_with_cache

CONFIG = {
    "survey_url": "https://survey.stackoverflow.co/datasets/stack-overflow-developer-survey-2024.zip",
    "output_path": os.getenv("OUTPUT_PATH", "data/survey_signals.parquet"),
}


def main() -> int:
    url = CONFIG["survey_url"]
    output_path = Path(CONFIG["output_path"])

    print(f"Fetching Stack Overflow Survey 2024...")
    try:
        zip_content = download_with_cache(url)
        z = zipfile.ZipFile(io.BytesIO(zip_content))

        print(f"Files in ZIP: {z.namelist()}")

        csv_filename = next(
            (f for f in z.namelist() if f.endswith("survey_results_public.csv")),
            None,
        )
        if not csv_filename:
            print("ERROR: Could not find survey_results_public.csv in ZIP", file=sys.stderr)
            return 1

        print(f"Extracting {csv_filename}...")
        csv_data = z.read(csv_filename)
        df = pl.read_csv(io.BytesIO(csv_data), infer_schema_length=5000, ignore_errors=True)
    except Exception as e:
        print(f"ERROR: Failed to download or process survey data: {e}", file=sys.stderr)
        return 1

    print(f"Raw shape: {df.shape}")

    # Columns of interest in the 2024 survey
    tech_cols = [
        "LanguageHaveWorkedWith",
        "DatabaseHaveWorkedWith",
        "PlatformHaveWorkedWith",
        "WebframeHaveWorkedWith",
    ]
    tech_cols = [c for c in tech_cols if c in df.columns]

    # Count occurrences of each technology (semicolon separated in the CSV)
    results = []
    for col in tech_cols:
        counts = (
            df.select(pl.col(col).str.split(";"))
            .explode(col)
            .drop_nulls()
            .group_by(col)
            .len()  # was .count() — deprecated in Polars ≥1.x
            .sort("len", descending=True)
        )
        counts = counts.rename({col: "technology", "len": f"count_{col}"})
        results.append(counts)

    if not results:
        print("ERROR: No technology columns found in survey data", file=sys.stderr)
        return 1

    final_df = results[0]
    for other_df in results[1:]:
        final_df = final_df.join(other_df, on="technology", how="full", coalesce=True)

    final_df = final_df.with_columns(pl.lit("2024").alias("survey_year"))

    print(f"Processed survey signals: {final_df.shape[0]} entities")
    print(final_df.head(10))

    output_path.parent.mkdir(parents=True, exist_ok=True)
    final_df.write_parquet(output_path)
    print(f"✅  Written: {output_path}")

    return 0


if __name__ == "__main__":
    sys.exit(main())

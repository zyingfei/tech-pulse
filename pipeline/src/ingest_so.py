#!/usr/bin/env python3
"""
Ingest Stack Overflow Developer Survey 2024 results.
"""

import os
import sys
import polars as pl
import requests
import zipfile
import io
from pathlib import Path

# Configuration
CONFIG = {
    "survey_url": "https://survey.stackoverflow.co/datasets/stack-overflow-developer-survey-2024.zip",
    "output_path": os.getenv("OUTPUT_PATH", "data/survey_signals.parquet"),
}

def main() -> int:
    url = CONFIG["survey_url"]
    output_path = Path(CONFIG["output_path"])

    print(f"Downloading Stack Overflow Survey 2024 from: {url}")
    try:
        response = requests.get(url)
        response.raise_for_status()
        z = zipfile.ZipFile(io.BytesIO(response.content))
        
        # List files in ZIP
        print(f"Files in ZIP: {z.namelist()}")
        
        # Look for the main results CSV
        csv_filename = next((f for f in z.namelist() if f.endswith("survey_results_public.csv")), None)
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

    # Columns of interest in 2024 survey:
    # LanguageHaveWorkedWith, LanguageWantToWorkWith, DatabaseHaveWorkedWith, etc.
    # We want to aggregate these to see popularity.
    
    # Selection of key tech columns
    tech_cols = ["LanguageHaveWorkedWith", "DatabaseHaveWorkedWith", "PlatformHaveWorkedWith", "WebframeHaveWorkedWith"]
    tech_cols = [c for c in tech_cols if c in df.columns]

    # Simple aggregation: Count occurrences of each technology (semicolon separated)
    results = []
    for col in tech_cols:
        # Split semicolon-delimited values and count
        counts = df.select(pl.col(col).str.split(";")).explode(col).drop_nulls().group_by(col).count().sort("count", descending=True)
        counts = counts.rename({col: "technology", "count": f"count_{col}"})
        results.append(counts)

    # Join results (outer join on technology)
    if not results:
        print("ERROR: No technology columns found in survey data", file=sys.stderr)
        return 1
        
    final_df = results[0]
    for other_df in results[1:]:
        final_df = final_df.join(other_df, on="technology", how="outer")

    final_df = final_df.with_columns(
        pl.lit("2024").alias("survey_year")
    )

    print(f"Processed survey signals: {final_df.shape[0]} entities")
    print(final_df.head(10))

    output_path.parent.mkdir(parents=True, exist_ok=True)
    final_df.write_parquet(output_path)
    print(f"✅  Written: {output_path}")

    return 0

if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
"""
Ingest Stack Overflow Developer Survey 2024 results.

Downloads the official survey ZIP and aggregates tech-usage counts across
every ``*HaveWorkedWith`` column plus the OS professional-use column.
Writes a consolidated survey_signals.parquet with one row per technology
and one count column per category.

Columns aggregated (2024 survey):
  - LanguageHaveWorkedWith
  - DatabaseHaveWorkedWith
  - PlatformHaveWorkedWith
  - WebframeHaveWorkedWith
  - EmbeddedHaveWorkedWith
  - MiscTechHaveWorkedWith         — Docker, Kafka, K8s, Redis, etc.
  - ToolsTechHaveWorkedWith        — git, webpack, gradle, maven, etc.
  - NEWCollabToolsHaveWorkedWith   — VSCode, IntelliJ, Vim, Cursor, etc.
  - OpSysProfessional use          — Linux distros, Windows, macOS
  - OfficeStackAsyncHaveWorkedWith — Trello, Jira, Notion, Confluence
  - OfficeStackSyncHaveWorkedWith  — Zoom, Slack, Teams
  - AISearchDevHaveWorkedWith      — Copilot, ChatGPT, Cursor, etc.

Previously only 4 of these 12 columns were ingested, which missed every
survey signal for container/runtime/tool/OS/AI tech and capped the output
at ~150 entities.  With the full column set we capture 300-500+ distinct
technologies.
"""

import io
import os
import sys
import zipfile
from pathlib import Path

import polars as pl

from utils import download_with_cache

CONFIG = {
    "survey_url": "https://survey.stackoverflow.co/datasets/stack-overflow-developer-survey-2024.zip",
    "output_path": os.getenv("OUTPUT_PATH", "data/survey_signals.parquet"),
}

# Columns carrying multi-value (semicolon-separated) tech lists. Keep the
# exact CSV header strings — note "OpSysProfessional use" contains a space.
# The count_<col> output column name strips spaces for sanity.
TECH_COLUMNS: tuple[str, ...] = (
    "LanguageHaveWorkedWith",
    "DatabaseHaveWorkedWith",
    "PlatformHaveWorkedWith",
    "WebframeHaveWorkedWith",
    "EmbeddedHaveWorkedWith",
    "MiscTechHaveWorkedWith",
    "ToolsTechHaveWorkedWith",
    "NEWCollabToolsHaveWorkedWith",
    "OpSysProfessional use",
    "OfficeStackAsyncHaveWorkedWith",
    "OfficeStackSyncHaveWorkedWith",
    "AISearchDevHaveWorkedWith",
)


def _count_column(df: pl.DataFrame, col: str) -> pl.DataFrame:
    """Return DataFrame(technology, count_<col>) for one multi-value column."""
    # Output column name without spaces — Postgres + consumers prefer it.
    out_name = f"count_{col.replace(' ', '_')}"
    return (
        df.select(pl.col(col).str.split(";"))
        .explode(col)
        .drop_nulls()
        .group_by(col)
        .len()
        .sort("len", descending=True)
        .rename({col: "technology", "len": out_name})
    )


def main() -> int:
    url = CONFIG["survey_url"]
    output_path = Path(CONFIG["output_path"])

    print("Fetching Stack Overflow Survey 2024...")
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

    tech_cols = [c for c in TECH_COLUMNS if c in df.columns]
    missing = [c for c in TECH_COLUMNS if c not in df.columns]
    if missing:
        # Not fatal — older survey years have different column sets.
        print(f"[warn] Survey CSV missing {len(missing)} expected tech columns: {missing}")
    print(f"Aggregating {len(tech_cols)} tech columns")

    results = [_count_column(df, col) for col in tech_cols]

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

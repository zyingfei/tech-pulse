#!/usr/bin/env python3
"""
Ingest GitHub Archive events for a specific hour and output events.parquet.

Downloads a single hour of GitHub event data from gharchive.org, flattens
the nested JSON into a tabular schema, and writes a Parquet file.
"""

import os
import sys
import gzip
import io
import json
from datetime import timezone
import polars as pl
from pathlib import Path

from _coverage import write_coverage
from utils import download_with_cache

CONFIG = {
    # Default to a recent hour; override with GH_ARCHIVE_URL env var.
    "gh_archive_url": os.getenv("GH_ARCHIVE_URL", "https://data.gharchive.org/2025-04-17-12.json.gz"),
    "output_path": os.getenv("OUTPUT_PATH", "data/gh_archive_events.parquet"),
    "max_events": int(os.getenv("MAX_EVENTS", "20000")),
}


def main() -> int:
    url = CONFIG["gh_archive_url"]
    output_path = Path(CONFIG["output_path"])
    max_events = CONFIG["max_events"]

    print(f"Fetching GH Archive hour...")
    try:
        buf = download_with_cache(url)

        # Stream-parse: decompress line by line, stop at max_events
        flattened = []
        with gzip.GzipFile(fileobj=io.BytesIO(buf)) as f:
            for line in f:
                if len(flattened) >= max_events:
                    break
                ev = json.loads(line)
                flattened.append({
                    "id": ev.get("id"),
                    "type": ev.get("type"),
                    "actor_login": ev.get("actor", {}).get("login"),
                    "repo_id": ev.get("repo", {}).get("id"),
                    "repo_name": ev.get("repo", {}).get("name"),
                    "created_at": ev.get("created_at"),
                })

        print(f"Parsed {len(flattened):,} events (limit: {max_events:,})")

    except Exception as e:
        print(f"ERROR: Failed to download or parse GH Archive: {e}", file=sys.stderr)
        return 1

    df = pl.DataFrame(flattened)

    # GH Archive timestamps are ISO 8601 with timezone (e.g. "2025-04-17T12:00:00Z")
    df = df.with_columns(
        pl.col("created_at")
        .str.to_datetime("%Y-%m-%dT%H:%M:%S%Z", time_zone="UTC")
        .alias("timestamp")
    )

    print(f"Processed shape: {df.shape}")
    print(df.head(5))

    output_path.parent.mkdir(parents=True, exist_ok=True)
    df.write_parquet(output_path)
    print(f"✅  Written: {output_path}")

    # Additive: per-source coverage JSON.  Failures here must not break the
    # ingest — the coverage gate will catch missing/empty coverage separately.
    try:
        min_ts = None
        max_ts = None
        if len(df) > 0 and "timestamp" in df.columns:
            ts_min = df["timestamp"].min()
            ts_max = df["timestamp"].max()
            # Polars returns naive or aware datetimes depending on the schema;
            # normalise to UTC-aware for the JSON encoder.
            if ts_min is not None and ts_min.tzinfo is None:
                ts_min = ts_min.replace(tzinfo=timezone.utc)
            if ts_max is not None and ts_max.tzinfo is None:
                ts_max = ts_max.replace(tzinfo=timezone.utc)
            min_ts, max_ts = ts_min, ts_max
        write_coverage(
            source="gh_archive",
            run_id=os.getenv("PIPELINE_RUN_ID"),
            rows_ingested=len(df),
            entities_covered=None,  # computed downstream in compute_mention_signals
            observed_at_min=min_ts,
            observed_at_max=max_ts,
        )
    except Exception as e:
        print(f"[gh_archive] WARNING: coverage write failed: {e}", file=sys.stderr)

    return 0


if __name__ == "__main__":
    sys.exit(main())

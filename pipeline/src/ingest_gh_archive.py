#!/usr/bin/env python3
"""
Ingest GitHub Archive events for a specific hour and output events.parquet.
"""

import os
import sys
import polars as pl
import gzip
import io
import json
from pathlib import Path
from utils import download_with_cache

# Configuration
CONFIG = {
    # One hour of GH Archive data as a sample
    "gh_archive_url": os.getenv("GH_ARCHIVE_URL", "https://data.gharchive.org/2024-06-01-00.json.gz"),
    "output_path": os.getenv("OUTPUT_PATH", "data/gh_archive_events.parquet"),
}

def main() -> int:
    url = CONFIG["gh_archive_url"]
    output_path = Path(CONFIG["output_path"])

    print(f"Fetching GH Archive hour...")
    try:
        # Using cache utility to avoid duplicate downloads
        buf = download_with_cache(url)
        
        # Decompress and parse line-delimited JSON
        with gzip.GzipFile(fileobj=io.BytesIO(buf)) as f:
            lines = f.readlines()
            
        print(f"Parsed {len(lines):,} events from GH Archive")
        
        # Convert to list of dicts (only first 20,000 for MVP sample)
        events = [json.loads(line) for line in lines[:20000]]
        
    except Exception as e:
        print(f"ERROR: Failed to download or parse GH Archive: {e}", file=sys.stderr)
        return 1

    # Flatten the structures we need
    flattened = []
    for ev in events:
        flattened.append({
            "id": ev.get("id"),
            "type": ev.get("type"),
            "actor_login": ev.get("actor", {}).get("login"),
            "repo_id": ev.get("repo", {}).get("id"),
            "repo_name": ev.get("repo", {}).get("name"),
            "created_at": ev.get("created_at"),
        })

    df = pl.DataFrame(flattened)
    
    # Cast timestamp
    df = df.with_columns(
        pl.col("created_at").str.to_datetime().alias("timestamp")
    )

    print(f"Processed shape: {df.shape}")
    print(df.head(5))

    output_path.parent.mkdir(parents=True, exist_ok=True)
    df.write_parquet(output_path)
    print(f"✅  Written: {output_path}")

    return 0

if __name__ == "__main__":
    sys.exit(main())

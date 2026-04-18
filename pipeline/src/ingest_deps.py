#!/usr/bin/env python3
"""
Ingest package metadata from Deps.dev API for a seed list of technologies.
"""

import os
import sys
import polars as pl
import json
from pathlib import Path
from utils import download_with_cache

# Seed technologies to fetch from Deps.dev
SEED_PACKAGES = [
    {"system": "NPM", "name": "react"},
    {"system": "NPM", "name": "vue"},
    {"system": "NPM", "name": "next"},
    {"system": "PYPI", "name": "pandas"},
    {"system": "PYPI", "name": "polars"},
    {"system": "MAVEN", "name": "org.springframework.boot:spring-boot-starter"},
]

CONFIG = {
    "api_base": "https://api.deps.dev/v3",
    "output_path": os.getenv("OUTPUT_PATH", "data/package_metadata.parquet"),
}

def fetch_package_info(system, name):
    url = f"{CONFIG['api_base']}/systems/{system}/packages/{name}"
    try:
        # Use cache utility to avoid duplicate API calls
        content = download_with_cache(url, cache_dir=".cache/api/deps_dev")
        return json.loads(content)
    except Exception as e:
        print(f"Warning: Failed to fetch {name} from {system}: {e}")
    return None

def main() -> int:
    output_path = Path(CONFIG["output_path"])
    
    print(f"Fetching metadata for {len(SEED_PACKAGES)} seed packages from Deps.dev...")
    
    results = []
    for pkg in SEED_PACKAGES:
        info = fetch_package_info(pkg["system"], pkg["name"])
        if info:
            results.append({
                "system": pkg["system"],
                "name": pkg["name"],
                "version": info.get("versions", [{}])[-1].get("version", "unknown") if info.get("versions") else "unknown",
                "description": "Fetched from deps.dev",
            })
            print(f"  - Found {pkg['name']} ({pkg['system']})")

    if not results:
        print("ERROR: No package metadata could be fetched", file=sys.stderr)
        return 1

    df = pl.DataFrame(results)
    
    print(f"Processed shape: {df.shape}")
    print(df.head(5))

    output_path.parent.mkdir(parents=True, exist_ok=True)
    df.write_parquet(output_path)
    print(f"✅  Written: {output_path}")

    return 0

if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
"""
Ingest package metadata from the Deps.dev API.

Pulls version metadata for a broad set of popular packages across NPM, PyPI,
and Maven.  Seeds come from data/seeds/popular_packages.json (~5k entries
sourced from PyPI download rankings and curated NPM/Maven top lists).

PIPELINE_DEPS_MAX_ROWS bounds the number of packages fetched per run so
smaller corpus profiles don't pay the full API cost.

Detailed per-version descriptions are only fetched for a bounded head of
the list (PIPELINE_DEPS_DESCRIPTION_HEAD) to keep the API call count low —
each package description needs one extra round-trip, so 5k×2=10k calls
becomes 5k + head ≈ 5.1k calls.
"""

import json
import os
import sys
from pathlib import Path

import polars as pl

from utils import download_with_cache

ROOT_DIR = Path(__file__).resolve().parents[2]

CONFIG = {
    "api_base": "https://api.deps.dev/v3",
    "output_path": os.getenv("OUTPUT_PATH", "data/package_metadata.parquet"),
}

# Seed list is checked in; this is a superset across registries.
SEED_FILE = ROOT_DIR / "data" / "seeds" / "popular_packages.json"

# A small hand-curated starter set used when the seed file is missing —
# mainly for smoke profile and local-only dev runs.
FALLBACK_SEEDS = [
    {"system": "NPM", "name": "react"},
    {"system": "NPM", "name": "express"},
    {"system": "PYPI", "name": "requests"},
    {"system": "PYPI", "name": "fastapi"},
    {"system": "MAVEN", "name": "org.springframework.boot:spring-boot-starter"},
]


def load_seed_packages(max_rows: int) -> list[dict]:
    """Return at most max_rows packages from the seed file (or fallback)."""
    if SEED_FILE.exists():
        with open(SEED_FILE) as f:
            seeds = json.load(f)
        print(f"  Loaded {len(seeds)} seed packages from {SEED_FILE.relative_to(ROOT_DIR)}")
    else:
        seeds = FALLBACK_SEEDS
        print(
            f"  Seed file {SEED_FILE} missing — using {len(seeds)} fallback seeds"
        )
    if len(seeds) > max_rows:
        seeds = seeds[:max_rows]
        print(f"  Capped to PIPELINE_DEPS_MAX_ROWS={max_rows}")
    return seeds


def fetch_package_info(system: str, name: str) -> dict | None:
    """Fetch package metadata from Deps.dev, returning None on failure."""
    url = f"{CONFIG['api_base']}/systems/{system}/packages/{name}"
    try:
        content = download_with_cache(url, cache_dir=".cache/api/deps_dev")
        return json.loads(content)
    except Exception as e:
        print(f"  ⚠ Skipping {system}/{name}: {e}")
        return None


def fetch_version_info(system: str, name: str, version: str) -> dict | None:
    """Fetch per-version metadata (contains the real description and license)."""
    url = f"{CONFIG['api_base']}/systems/{system}/packages/{name}/versions/{version}"
    try:
        content = download_with_cache(url, cache_dir=".cache/api/deps_dev")
        return json.loads(content)
    except Exception as e:
        print(f"  ⚠ Skipping version detail for {name}@{version}: {e}")
        return None


def main() -> int:
    output_path = Path(CONFIG["output_path"])

    max_rows = int(os.getenv("PIPELINE_DEPS_MAX_ROWS", "5000"))
    description_head = int(os.getenv("PIPELINE_DEPS_DESCRIPTION_HEAD", "100"))

    seeds = load_seed_packages(max_rows)
    print(
        f"Fetching metadata for {len(seeds)} seed packages from Deps.dev "
        f"(description head={description_head})..."
    )

    results = []
    for idx, pkg in enumerate(seeds):
        info = fetch_package_info(pkg["system"], pkg["name"])
        if not info:
            continue

        versions = info.get("versions", [])
        latest_version = (
            versions[-1].get("versionKey", {}).get("version", "unknown")
            if versions
            else "unknown"
        )

        description = ""
        # Only fetch the extra per-version detail for the top-N packages —
        # keeps total API calls close to 1 per package instead of 2.
        if idx < description_head and latest_version != "unknown":
            ver_info = fetch_version_info(pkg["system"], pkg["name"], latest_version)
            if ver_info:
                description = ver_info.get("description", "") or ver_info.get(
                    "registryInfo", {}
                ).get("description", "")

        results.append(
            {
                "system": pkg["system"],
                "name": pkg["name"],
                "latest_version": latest_version,
                "version_count": len(versions),
                "description": description or f"{pkg['name']} ({pkg['system']})",
            }
        )
        if (idx + 1) % 500 == 0:
            print(f"  ... {idx + 1}/{len(seeds)} processed")

    if not results:
        print("ERROR: No package metadata could be fetched", file=sys.stderr)
        return 1

    df = pl.DataFrame(results)

    print(f"\nProcessed shape: {df.shape}")
    print(df.head(5))

    output_path.parent.mkdir(parents=True, exist_ok=True)
    df.write_parquet(output_path)
    print(f"✅  Written: {output_path} ({df.shape[0]} rows)")

    return 0


if __name__ == "__main__":
    sys.exit(main())

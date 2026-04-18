#!/usr/bin/env python3
"""
Ingest package metadata from the Deps.dev API.

Fetches version history, descriptions, and license info for a seed list
of popular packages across NPM, PyPI, and Maven.  The seed list can be
extended by editing SEED_PACKAGES below.
"""

import os
import sys
import json
import polars as pl
from pathlib import Path
from utils import download_with_cache

# Seed technologies to fetch — extend this list as needed.
SEED_PACKAGES = [
    # NPM
    {"system": "NPM", "name": "react"},
    {"system": "NPM", "name": "vue"},
    {"system": "NPM", "name": "next"},
    {"system": "NPM", "name": "angular"},
    {"system": "NPM", "name": "svelte"},
    {"system": "NPM", "name": "express"},
    {"system": "NPM", "name": "axios"},
    {"system": "NPM", "name": "lodash"},
    {"system": "NPM", "name": "typescript"},
    {"system": "NPM", "name": "webpack"},
    {"system": "NPM", "name": "vite"},
    {"system": "NPM", "name": "tailwindcss"},
    # PyPI
    {"system": "PYPI", "name": "pandas"},
    {"system": "PYPI", "name": "polars"},
    {"system": "PYPI", "name": "numpy"},
    {"system": "PYPI", "name": "fastapi"},
    {"system": "PYPI", "name": "flask"},
    {"system": "PYPI", "name": "django"},
    {"system": "PYPI", "name": "requests"},
    {"system": "PYPI", "name": "scikit-learn"},
    {"system": "PYPI", "name": "torch"},
    {"system": "PYPI", "name": "transformers"},
    # Maven
    {"system": "MAVEN", "name": "org.springframework.boot:spring-boot-starter"},
    {"system": "MAVEN", "name": "com.google.guava:guava"},
]

CONFIG = {
    "api_base": "https://api.deps.dev/v3",
    "output_path": os.getenv("OUTPUT_PATH", "data/package_metadata.parquet"),
}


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

    print(f"Fetching metadata for {len(SEED_PACKAGES)} seed packages from Deps.dev...")

    results = []
    for pkg in SEED_PACKAGES:
        info = fetch_package_info(pkg["system"], pkg["name"])
        if not info:
            continue

        versions = info.get("versions", [])
        latest_version = versions[-1].get("versionKey", {}).get("version", "unknown") if versions else "unknown"

        # Try to get the real description from the latest version endpoint
        description = ""
        if latest_version != "unknown":
            ver_info = fetch_version_info(pkg["system"], pkg["name"], latest_version)
            if ver_info:
                description = ver_info.get("description", "")
                if not description:
                    # Some responses nest it differently
                    description = ver_info.get("registryInfo", {}).get("description", "")

        results.append({
            "system": pkg["system"],
            "name": pkg["name"],
            "latest_version": latest_version,
            "version_count": len(versions),
            "description": description or f"{pkg['name']} ({pkg['system']})",
        })
        print(f"  ✓ {pkg['name']} ({pkg['system']}) — {latest_version}, {len(versions)} versions")

    if not results:
        print("ERROR: No package metadata could be fetched", file=sys.stderr)
        return 1

    df = pl.DataFrame(results)

    print(f"\nProcessed shape: {df.shape}")
    print(df.head(10))

    output_path.parent.mkdir(parents=True, exist_ok=True)
    df.write_parquet(output_path)
    print(f"✅  Written: {output_path}")

    return 0


if __name__ == "__main__":
    sys.exit(main())

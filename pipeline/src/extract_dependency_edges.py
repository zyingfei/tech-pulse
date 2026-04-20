#!/usr/bin/env python3
"""Extract dependency edges from deps.dev API data.

Reads the package list from package_metadata.parquet, fetches dependency
information from the deps.dev API, and matches dependencies to resolved
entities to produce depends_on edges.

Output: data/edges/dependency_edges.parquet
"""

import json
import os
import sys
from pathlib import Path

import polars as pl
from utils import download_with_cache

ROOT_DIR = Path(__file__).resolve().parents[2]
DATA_DIR = ROOT_DIR / "data"

API_BASE = "https://api.deps.dev/v3"


def _build_entity_lookup(snapshot_path: Path) -> dict[str, str]:
    """Build a lowercase name → entity_id lookup from entity snapshot + aliases."""
    lookup: dict[str, str] = {}
    df = pl.read_parquet(snapshot_path)
    for row in df.iter_rows(named=True):
        eid = row["entity_id"]
        # Canonical name (slugified)
        lookup[row["canonical_name"].lower()] = eid
        # Display name
        lookup[row["display_name"].lower()] = eid
        # Aliases
        aliases = row.get("aliases") or []
        for alias in aliases:
            lookup[alias.lower()] = eid

    return lookup


def _fetch_dependencies(system: str, name: str, version: str) -> list[dict]:
    """Fetch direct dependencies for a package version from deps.dev."""
    url = f"{API_BASE}/systems/{system}/packages/{name}/versions/{version}:dependencies"
    try:
        content = download_with_cache(url, cache_dir=".cache/api/deps_dev_deps")
        data = json.loads(content)
        deps = []
        for node in data.get("nodes", []):
            relation = node.get("relation", "")
            if relation == "DIRECT":
                vk = node.get("versionKey", {})
                dep_name = vk.get("name", "")
                if dep_name:
                    deps.append({
                        "name": dep_name,
                        "system": vk.get("system", system),
                    })
        return deps
    except Exception as e:
        print(f"  ⚠ Could not fetch deps for {system}/{name}@{version}: {e}")
        return []


def main() -> int:
    snapshot_path = Path(os.getenv(
        "ENTITY_SNAPSHOT_PATH", str(DATA_DIR / "entity_snapshot.parquet")
    ))
    pkg_path = Path(os.getenv(
        "PACKAGE_METADATA_PATH", str(DATA_DIR / "package_metadata.parquet")
    ))
    output_path = Path(os.getenv(
        "OUTPUT_PATH", str(DATA_DIR / "edges" / "dependency_edges.parquet")
    ))

    if not snapshot_path.exists():
        print(f"[deps] entity snapshot not found: {snapshot_path}", file=sys.stderr)
        return 1
    if not pkg_path.exists():
        print(f"[deps] package metadata not found: {pkg_path}", file=sys.stderr)
        return 1

    print("[deps] building entity lookup...")
    lookup = _build_entity_lookup(snapshot_path)
    print(f"[deps] {len(lookup)} name→entity mappings loaded")

    print("[deps] reading package metadata...")
    df_pkg = pl.read_parquet(pkg_path)
    print(f"[deps] {df_pkg.shape[0]} packages to process")

    edges: list[dict] = []
    for row in df_pkg.iter_rows(named=True):
        system = row["system"]
        name = row["name"]
        version = row["latest_version"]
        if version == "unknown":
            continue

        # Resolve the package itself to an entity
        pkg_name_lower = name.lower()
        # Strip Maven group prefix for matching
        simple_name = pkg_name_lower.split(":")[-1] if ":" in pkg_name_lower else pkg_name_lower
        from_entity = lookup.get(simple_name) or lookup.get(pkg_name_lower)
        if not from_entity:
            print(f"  ⚠ Package {name} not found in entity lookup, skipping")
            continue

        deps = _fetch_dependencies(system, name, version)
        print(f"  {name} ({system}) → {len(deps)} direct dependencies")

        for dep in deps:
            dep_name_lower = dep["name"].lower()
            dep_simple = dep_name_lower.split(":")[-1] if ":" in dep_name_lower else dep_name_lower
            to_entity = lookup.get(dep_simple) or lookup.get(dep_name_lower)
            if to_entity and to_entity != from_entity:
                edges.append({
                    "from_entity_id": from_entity,
                    "to_entity_id": to_entity,
                    "relation_type": "depends_on",
                    "weight": 1.0,
                    "source": "deps_dev",
                })

    if not edges:
        print("[deps] no dependency edges found")
        # Write empty parquet with correct schema
        df_edges = pl.DataFrame({
            "from_entity_id": pl.Series([], dtype=pl.Utf8),
            "to_entity_id": pl.Series([], dtype=pl.Utf8),
            "relation_type": pl.Series([], dtype=pl.Utf8),
            "weight": pl.Series([], dtype=pl.Float64),
            "source": pl.Series([], dtype=pl.Utf8),
        })
    else:
        df_edges = pl.DataFrame(edges)
        # Deduplicate: keep highest weight per (from, to, relation_type)
        df_edges = (
            df_edges.group_by(["from_entity_id", "to_entity_id", "relation_type"])
            .agg([
                pl.col("weight").max(),
                pl.col("source").first(),
            ])
        )

    output_path.parent.mkdir(parents=True, exist_ok=True)
    df_edges.write_parquet(output_path)
    print(f"[deps] ✅ {df_edges.shape[0]} dependency edges → {output_path}")
    return 0


if __name__ == "__main__":
    sys.exit(main())

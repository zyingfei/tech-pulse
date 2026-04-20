#!/usr/bin/env python3
"""
Ingest technology entities from Wikidata via SPARQL.

Runs one lightweight query per tech category to stay within the Wikidata
60-second query timeout, then merges and deduplicates the results.
"""

import os
import sys
import time
import json
from pathlib import Path

import polars as pl

from utils import download_with_cache

CONFIG = {
    "sparql_endpoint": "https://query.wikidata.org/sparql",
    "output_path": os.getenv("OUTPUT_PATH", "data/tech_entities_wikidata.parquet"),
}

# Each entry: (wikidata_qid, type_label)
CATEGORIES = [
    ("Q9143",     "language"),       # Programming language
    ("Q188860",   "library"),        # Software library
    ("Q183046",   "framework"),      # Software framework
    ("Q8513",     "database"),       # Database management system (filtered by P277/P178/P1324)
    ("Q28539",    "infrastructure"), # Web server
    ("Q1366112",  "devops"),         # Build automation software
    ("Q19846764", "monitoring"),     # Monitoring software
    ("Q1071517",  "devops"),         # Version control software
    ("Q862889",   "search"),         # Search engine software
    ("Q17053950", "infrastructure"), # Platform software (Kubernetes, etc.)
    ("Q506883",   "devops"),         # Package manager
    ("Q15543073", "devops"),         # Configuration management software
    ("Q1193441",  "infrastructure"), # Container virtualization (Docker, Podman, containerd, LXC)
    ("Q59564276", "infrastructure"), # Cloud-native software (Helm, Istio, etc.)
]

# Per-category query — no GROUP BY / GROUP_CONCAT (aliases fetched separately)
# The FILTER requires at least one software-specific property to exclude non-tech entities
# (archival databases, scientific databases, cultural collections, etc.):
#   P277 — written in programming language (item is implemented in some language)
#   P178 — developer / publisher (a software company or open-source org)
#   P1324 — source code repository URL (GitHub, GitLab, etc.)
PER_CATEGORY_QUERY = """\
SELECT DISTINCT ?item ?itemLabel ?itemDescription
WHERE {{
  ?item wdt:P31/wdt:P279* wd:{qid} .
  FILTER(
    EXISTS {{ ?item wdt:P277 [] }} ||
    EXISTS {{ ?item wdt:P178 [] }} ||
    EXISTS {{ ?item wdt:P1324 [] }}
  )
  SERVICE wikibase:label {{ bd:serviceParam wikibase:language "en". }}
}}
LIMIT {limit}
"""

# Light alias query run after entity harvest (one bulk lookup per batch)
ALIAS_QUERY = """\
SELECT ?item (GROUP_CONCAT(DISTINCT ?alias; separator="|") AS ?aliases)
WHERE {{
  VALUES ?item {{ {items} }}
  OPTIONAL {{ ?item skos:altLabel ?alias . FILTER(LANG(?alias) = "en") }}
}}
GROUP BY ?item
LIMIT {limit}
"""

HEADERS = {
    "User-Agent": "TechPulseBot/1.1 (https://github.com/zyingfei/tech-pulse)",
    "Accept": "application/sparql-results+json",
    "Content-Type": "application/x-www-form-urlencoded",
}

SPARQL_RETRY_DELAY = 5  # seconds between retries
SPARQL_RETRIES = 2


def _sparql(endpoint: str, query: str) -> list[dict]:
    """Execute a SPARQL query and return bindings, retrying on 429/5xx."""
    for attempt in range(SPARQL_RETRIES + 1):
        try:
            content = download_with_cache(
                endpoint,
                cache_dir=".cache/api/wikidata",
                method="POST",
                data={"query": query},
                headers=HEADERS,
            )
            return json.loads(content).get("results", {}).get("bindings", [])
        except Exception as exc:
            if attempt < SPARQL_RETRIES:
                print(f"  [Retry {attempt + 1}] {exc}  — waiting {SPARQL_RETRY_DELAY}s")
                time.sleep(SPARQL_RETRY_DELAY)
            else:
                raise


def fetch_category(endpoint: str, qid: str, type_label: str, per_cat_limit: int) -> list[dict]:
    """Fetch entities for a single Wikidata category."""
    query = PER_CATEGORY_QUERY.format(qid=qid, limit=per_cat_limit)
    print(f"  [{qid}] querying ({type_label}) ...")
    bindings = _sparql(endpoint, query)
    rows = []
    for b in bindings:
        wd_id = b.get("item", {}).get("value", "").split("/")[-1]
        if not wd_id:
            continue
        rows.append({
            "wd_id": wd_id,
            "display_name": b.get("itemLabel", {}).get("value", ""),
            "description": b.get("itemDescription", {}).get("value", ""),
            "type": type_label,
        })
    print(f"  [{qid}] {len(rows)} entities")
    return rows


def fetch_aliases(endpoint: str, wd_ids: list[str], batch_size: int = 200) -> dict[str, str]:
    """Fetch en aliases for a list of Wikidata IDs in batches."""
    alias_map: dict[str, str] = {}
    for i in range(0, len(wd_ids), batch_size):
        batch = wd_ids[i : i + batch_size]
        items_str = " ".join(f"wd:{wid}" for wid in batch)
        query = ALIAS_QUERY.format(items=items_str, limit=batch_size * 20)
        try:
            bindings = _sparql(endpoint, query)
        except Exception as exc:
            print(f"  [aliases] batch {i//batch_size} failed: {exc} — skipping aliases for batch")
            continue
        for b in bindings:
            wd_id = b.get("item", {}).get("value", "").split("/")[-1]
            aliases = b.get("aliases", {}).get("value", "")
            if wd_id and aliases:
                alias_map[wd_id] = aliases
    return alias_map


def main() -> int:
    endpoint = CONFIG["sparql_endpoint"]
    output_path = Path(CONFIG["output_path"])
    # Per-category limit; total may be up to len(CATEGORIES) * this
    per_cat_limit = int(os.getenv("PIPELINE_WIKIDATA_LIMIT", "5000"))

    print(f"Fetching technology entities from Wikidata (limit={per_cat_limit})...")

    all_rows: dict[str, dict] = {}  # wd_id → row (dedup by wd_id)
    for qid, type_label in CATEGORIES:
        try:
            rows = fetch_category(endpoint, qid, type_label, per_cat_limit)
        except Exception as exc:
            print(f"  [{qid}] ERROR: {exc} — skipping category", file=sys.stderr)
            continue
        for row in rows:
            wid = row["wd_id"]
            if wid not in all_rows:
                all_rows[wid] = row
            # If already seen with a different type, keep first type (first category wins)

    if not all_rows:
        print("ERROR: No technology entities returned from Wikidata", file=sys.stderr)
        return 1

    print(f"Total unique entities before alias fetch: {len(all_rows)}")

    # Fetch aliases in batches
    print("Fetching aliases...")
    alias_map = fetch_aliases(endpoint, list(all_rows.keys()))
    for wid, aliases in alias_map.items():
        if wid in all_rows:
            all_rows[wid]["aliases"] = aliases

    # Build DataFrame
    rows_list = list(all_rows.values())
    for r in rows_list:
        r.setdefault("aliases", "")

    df = pl.DataFrame(rows_list)
    df = df.with_columns(
        pl.col("display_name")
        .str.to_lowercase()
        .str.replace_all(r"[^a-z0-9]", "-")
        .alias("canonical_name")
    )

    print(f"Wikidata entities fetched: {df.shape[0]}")
    print(df.head(5))

    output_path.parent.mkdir(parents=True, exist_ok=True)
    df.write_parquet(output_path)
    print(f"✅  Written: {output_path}")
    return 0


if __name__ == "__main__":
    sys.exit(main())

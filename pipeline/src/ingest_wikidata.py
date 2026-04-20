#!/usr/bin/env python3
"""
Ingest technology entities from Wikidata via SPARQL.
"""

import os
import sys
import polars as pl
import json
from pathlib import Path
from utils import download_with_cache

# Configuration
CONFIG = {
    "sparql_endpoint": "https://query.wikidata.org/sparql",
    "output_path": os.getenv("OUTPUT_PATH", "data/tech_entities_wikidata.parquet"),
}

# The SPARQL query to fetch technology entities
QUERY = """
SELECT ?item ?itemLabel ?itemDescription ?typeLabel (GROUP_CONCAT(DISTINCT ?alias; separator="|") AS ?aliases)
WHERE {
  {
    ?item wdt:P31/wdt:P279* wd:Q9143 . # Programming Language
    BIND("language" AS ?typeLabel)
  } UNION {
    ?item wdt:P31/wdt:P279* wd:Q188860 . # Software Library
    BIND("library" AS ?typeLabel)
  } UNION {
    ?item wdt:P31/wdt:P279* wd:Q183046 . # Software Framework
    BIND("framework" AS ?typeLabel)
  } UNION {
    ?item wdt:P31/wdt:P279* wd:Q8513 . # Database management system
    BIND("database" AS ?typeLabel)
  } UNION {
    ?item wdt:P31/wdt:P279* wd:Q28539 . # Web server
    BIND("infrastructure" AS ?typeLabel)
  } UNION {
    ?item wdt:P31/wdt:P279* wd:Q1366112 . # Build automation software
    BIND("devops" AS ?typeLabel)
  } UNION {
    ?item wdt:P31/wdt:P279* wd:Q19846764 . # Monitoring software
    BIND("monitoring" AS ?typeLabel)
  } UNION {
    ?item wdt:P31/wdt:P279* wd:Q1071517 . # Version control software
    BIND("devops" AS ?typeLabel)
  } UNION {
    ?item wdt:P31/wdt:P279* wd:Q862889 . # Search engine software
    BIND("search" AS ?typeLabel)
  } UNION {
    ?item wdt:P31/wdt:P279* wd:Q17053950 . # Platform software (Docker, etc.)
    BIND("infrastructure" AS ?typeLabel)
  } UNION {
    ?item wdt:P31/wdt:P279* wd:Q506883 . # Package manager
    BIND("devops" AS ?typeLabel)
  } UNION {
    ?item wdt:P31/wdt:P279* wd:Q15543073 . # Configuration management software
    BIND("devops" AS ?typeLabel)
  } UNION {
    ?item wdt:P31/wdt:P279* wd:Q7397 . # Generic software — filtered to tech-relevant by requiring P18 image or P856 website or P1324 source code repository
    FILTER EXISTS { ?item wdt:P1324 [] }  # Must have a source code repository
    BIND("software" AS ?typeLabel)
  }

  # Get labels and descriptions
  SERVICE wikibase:label { bd:serviceParam wikibase:language "en". }

  # Get aliases
  OPTIONAL { ?item skos:altLabel ?alias . FILTER(LANG(?alias) = "en") }
}
GROUP BY ?item ?itemLabel ?itemDescription ?typeLabel
LIMIT $LIMIT
"""

def main() -> int:
    endpoint = CONFIG["sparql_endpoint"]
    output_path = Path(CONFIG["output_path"])
    wikidata_limit = int(os.getenv("PIPELINE_WIKIDATA_LIMIT", "5000"))
    query = QUERY.replace("$LIMIT", str(wikidata_limit))

    print(f"Fetching technology entities from Wikidata (limit={wikidata_limit})...")
    
    # Wikidata WDQS requires a descriptive User-Agent
    # and Content-Type: application/x-www-form-urlencoded for POST queries
    headers = {
        "User-Agent": "TechPulseBot/1.1 (https://github.com/zyingfei/tech-pulse; contact: yingfei@example.com)",
        "Accept": "application/sparql-results+json",
        "Content-Type": "application/x-www-form-urlencoded"
    }
    
    # Using POST safely handles long queries without hitting URL length limits
    payload = {"query": query}
    
    try:
        # Pass headers and POST data to the cache utility
        content = download_with_cache(
            endpoint, 
            cache_dir=".cache/api/wikidata", 
            method="POST", 
            data=payload, 
            headers=headers
        )
        data = json.loads(content)
    except Exception as e:
        print(f"ERROR: Wikidata query failed: {e}", file=sys.stderr)
        return 1

    # Extract results
    results = data.get("results", {}).get("bindings", [])
    rows = []
    for res in results:
        rows.append({
            "wd_id": res.get("item", {}).get("value", "").split("/")[-1],
            "display_name": res.get("itemLabel", {}).get("value", ""),
            "description": res.get("itemDescription", {}).get("value", ""),
            "type": res.get("typeLabel", {}).get("value", ""),
            "aliases": res.get("aliases", {}).get("value", ""),
        })

    if not rows:
        print("ERROR: No technology entities returned from Wikidata", file=sys.stderr)
        return 1

    df = pl.DataFrame(rows)
    
    # Derive canonical_name
    df = df.with_columns(
        pl.col("display_name").str.to_lowercase().str.replace_all(r"[^a-z0-9]", "-").alias("canonical_name")
    )

    print(f"Wikidata entities fetched: {df.shape[0]}")
    print(df.head(5))

    output_path.parent.mkdir(parents=True, exist_ok=True)
    df.write_parquet(output_path)
    print(f"✅  Written: {output_path}")

    return 0

if __name__ == "__main__":
    sys.exit(main())

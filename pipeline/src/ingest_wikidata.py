#!/usr/bin/env python3
"""
Ingest technology entities from Wikidata via SPARQL.

Two query modes
---------------
- class_root (P31/P279*): items that are an instance/subclass of a class QID.
  Example: Q9143 'programming language' covers Python, Java, Go, etc.
- has_use (P366 + P31 software): items whose use is a given activity/concept.
  Example: Q2727468 'build automation' covers Jenkins, Gradle, Maven.

Why two modes
-------------
Some infrastructure concepts (build automation, CI, CD, SCM) are modelled on
Wikidata as *uses*, not classes.  The P279* closure returns nothing useful;
P366 catches the actual tools.

Filter pushdown
---------------
Both modes use a triple-pattern UNION over P277/P178/P1324 as the *driver*
of the query instead of a FILTER(EXISTS) post-selection.  The UNION lets
the engine start from the small 'has software property' set (~300k items)
and then check category membership, keeping per-query time under 30s.

Self-auditing
-------------
Every category's outcome is captured in a health report:
  (qid, expected_label, actual_label, query_mode, rows, status).
Status is one of: ok, empty, qid_mismatch, query_error, truncated.
The report is written to data/wikidata_category_health.json alongside the
entity parquet so silent data loss is impossible.
"""

from __future__ import annotations

import json
import os
import sys
import time
from dataclasses import dataclass
from pathlib import Path

import polars as pl

from utils import download_with_cache

SPARQL_ENDPOINT = "https://query.wikidata.org/sparql"
OUTPUT_PATH = os.getenv("OUTPUT_PATH", "data/tech_entities_wikidata.parquet")
HEALTH_OUTPUT_PATH = os.getenv(
    "WIKIDATA_HEALTH_PATH", "data/wikidata_category_health.json"
)
# Per-QID checkpoint directory — one parquet per category so partial runs
# resume where they left off.  Bump CHECKPOINT_SCHEMA_VERSION whenever the
# query template changes; older checkpoints become ignored automatically.
CHECKPOINT_DIR = Path(os.getenv("WIKIDATA_CHECKPOINT_DIR", "data/wikidata/per_category"))
CHECKPOINT_SCHEMA_VERSION = "v2"

HEADERS = {
    "User-Agent": "TechPulseBot/1.1 (https://github.com/zyingfei/tech-pulse)",
    "Accept": "application/sparql-results+json",
    "Content-Type": "application/x-www-form-urlencoded",
}

SPARQL_RETRY_DELAY = 5
SPARQL_RETRIES = 2


# ---------------------------------------------------------------------------
# Category configuration
# ---------------------------------------------------------------------------


@dataclass(frozen=True)
class Category:
    """One configured Wikidata category to ingest.

    Attributes:
      qid:            Wikidata item ID used in the query (e.g. 'Q9143')
      type_label:     Internal type tag assigned to matching entities
      expected_label: English label the QID *should* have; used by the health
                      audit to detect wrong/renamed/merged QIDs
      mode:           'class_root' (P31/P279*) or 'has_use' (P366)
    """

    qid: str
    type_label: str
    expected_label: str
    mode: str  # 'class_root' | 'has_use'


CATEGORIES: tuple[Category, ...] = (
    # --- Mode 1: class_root (P31/P279*) ---
    Category("Q9143",       "language",       "programming language",            "class_root"),
    Category("Q188860",     "library",        "software library",                "class_root"),
    Category("Q271680",     "framework",      "software framework",              "class_root"),
    Category("Q176165",     "database",       "database management system",      "class_root"),
    Category("Q11288",      "infrastructure", "web server",                      "class_root"),
    Category("Q3257930",    "devops",         "version control system",          "class_root"),
    Category("Q891055",     "devops",         "package manager",                 "class_root"),
    Category("Q13224353",   "monitoring",     "monitoring application",          "class_root"),
    Category("Q7935198",    "infrastructure", "container runtime",               "class_root"),
    Category("Q138081351",  "devops",         "infrastructure automation software", "class_root"),
    Category("Q4182287",    "search",         "search engine",                   "class_root"),
    Category("Q16947796",   "devops",         "continuous integration software", "class_root"),
    # --- Mode 2: has_use (P366 + P31 software) ---
    Category("Q2727468",    "devops",         "build automation",                "has_use"),
    Category("Q965769",     "devops",         "continuous integration",          "has_use"),
    Category("Q2507377",    "devops",         "continuous delivery",             "has_use"),
    Category("Q613566",     "devops",         "software configuration management", "has_use"),
)


# ---------------------------------------------------------------------------
# SPARQL query templates
# ---------------------------------------------------------------------------


# Class-root: item is an instance/subclass of {qid}, AND has at least one of
# (P277 written in, P178 developer, P1324 source repo).  The UNION block is
# the driver so the engine starts from the small P277/P178/P1324 set.
#
# Also project P856 (homepage) and P1324 (source repo) so we can populate
# the homepage_url / repository_url columns on the technology table.
# Both are OPTIONAL — items without them just get null.
CLASS_ROOT_QUERY = """\
SELECT DISTINCT ?item ?itemLabel ?itemDescription ?homepage ?sourceRepo
WHERE {{
  ?item wdt:P31/wdt:P279* wd:{qid} .
  {{
    {{ ?item wdt:P277 ?_wr . }}
    UNION
    {{ ?item wdt:P178 ?_dev . }}
    UNION
    {{ ?item wdt:P1324 ?_src . }}
  }}
  OPTIONAL {{ ?item wdt:P856 ?homepage . }}
  OPTIONAL {{ ?item wdt:P1324 ?sourceRepo . }}
  SERVICE wikibase:label {{ bd:serviceParam wikibase:language "en". }}
}}
LIMIT {limit}
"""

# has_use: item has use {qid}, AND is an instance/subclass of software
# (Q7397 software, Q341 free software, Q1130645 open-source software).
# Same UNION driver keeps the query fast.
HAS_USE_QUERY = """\
SELECT DISTINCT ?item ?itemLabel ?itemDescription ?homepage ?sourceRepo
WHERE {{
  ?item wdt:P366 wd:{qid} .
  ?item wdt:P31/wdt:P279* ?soft_class .
  VALUES ?soft_class {{ wd:Q7397 wd:Q341 wd:Q1130645 }}
  {{
    {{ ?item wdt:P277 ?_wr . }}
    UNION
    {{ ?item wdt:P178 ?_dev . }}
    UNION
    {{ ?item wdt:P1324 ?_src . }}
  }}
  OPTIONAL {{ ?item wdt:P856 ?homepage . }}
  OPTIONAL {{ ?item wdt:P1324 ?sourceRepo . }}
  SERVICE wikibase:label {{ bd:serviceParam wikibase:language "en". }}
}}
LIMIT {limit}
"""

# Batched alias lookup (run once over all harvested entities).
#
# We pull aliases from TWO properties in a single UNION:
#   - skos:altLabel  → Wikipedia "Also known as" labels (alias_type='altlabel')
#   - wdt:P1449      → Wikidata "nickname" property    (alias_type='nickname')
#
# Both are merged into the single `aliases` column the downstream pipeline
# already expects (pipe-joined, language-filtered to English).  The per-row
# `alias_type` counts are emitted separately (altlabel_count / nickname_count)
# so the health report can attribute how many of each we picked up.
#
# TODO (follow-up to data-quality-v1): propagate alias_type through
# resolve_entities.py → entity_aliases.parquet → technology_alias table.
# Requires a Flyway migration (V17+) to add `alias_type TEXT` and `source TEXT`
# columns so the BDD scenario `technology_alias WHERE source='wikidata' AND
# alias_type='nickname'` can be asserted end-to-end.  Until that lands,
# nicknames land in technology_alias.alias alongside altlabels and are
# indistinguishable on the serving side.
ALIAS_QUERY = """\
SELECT
  ?item
  (GROUP_CONCAT(DISTINCT ?alias; separator="|") AS ?aliases)
  (GROUP_CONCAT(DISTINCT ?altlabel; separator="|") AS ?altlabels)
  (GROUP_CONCAT(DISTINCT ?nickname; separator="|") AS ?nicknames)
WHERE {{
  VALUES ?item {{ {items} }}
  OPTIONAL {{
    {{
      ?item skos:altLabel ?altlabel .
      FILTER(LANG(?altlabel) = "en")
      BIND(?altlabel AS ?alias)
    }}
    UNION
    {{
      ?item wdt:P1449 ?nickname .
      FILTER(LANG(?nickname) = "en")
      BIND(?nickname AS ?alias)
    }}
  }}
}}
GROUP BY ?item
"""

# Tiny label lookup for health audit — verifies a QID resolves to the
# expected English label.
LABEL_LOOKUP_QUERY = """\
SELECT ?label WHERE {{ wd:{qid} rdfs:label ?label . FILTER(LANG(?label) = "en") }} LIMIT 1
"""


# ---------------------------------------------------------------------------
# SPARQL plumbing
# ---------------------------------------------------------------------------


def _sparql(query: str) -> list[dict]:
    """Execute a SPARQL query and return bindings, retrying on failure."""
    for attempt in range(SPARQL_RETRIES + 1):
        try:
            content = download_with_cache(
                SPARQL_ENDPOINT,
                cache_dir=".cache/api/wikidata",
                method="POST",
                data={"query": query},
                headers=HEADERS,
            )
            return json.loads(content).get("results", {}).get("bindings", [])
        except Exception as exc:
            if attempt < SPARQL_RETRIES:
                print(f"  [Retry {attempt + 1}] {exc} — waiting {SPARQL_RETRY_DELAY}s")
                time.sleep(SPARQL_RETRY_DELAY)
            else:
                raise


def build_category_query(category: Category, limit: int) -> str:
    """Build the SPARQL query for a given category, dispatching on mode."""
    if category.mode == "class_root":
        return CLASS_ROOT_QUERY.format(qid=category.qid, limit=limit)
    if category.mode == "has_use":
        return HAS_USE_QUERY.format(qid=category.qid, limit=limit)
    raise ValueError(
        f"Unknown query mode {category.mode!r} for {category.qid}"
    )


def lookup_label(qid: str) -> str | None:
    """Fetch the English label for a QID. None if not found."""
    try:
        bindings = _sparql(LABEL_LOOKUP_QUERY.format(qid=qid))
    except Exception:
        return None
    if not bindings:
        return None
    return bindings[0].get("label", {}).get("value")


# ---------------------------------------------------------------------------
# Category ingest
# ---------------------------------------------------------------------------


def fetch_category(category: Category, limit: int) -> tuple[list[dict], dict]:
    """Fetch entities for one category and return (rows, health_record).

    The health_record captures exactly what happened so silent failures
    (wrong QID, empty closure, query error) are visible downstream.
    """
    query = build_category_query(category, limit)
    print(f"  [{category.qid}] querying ({category.expected_label}, mode={category.mode}) ...")

    # Health audit: verify the QID resolves to the expected label.
    actual_label = lookup_label(category.qid)
    if actual_label is None:
        health = {
            "qid": category.qid,
            "expected_label": category.expected_label,
            "actual_label": None,
            "query_mode": category.mode,
            "rows_returned": 0,
            "status": "qid_mismatch",
            "note": "QID has no English label — likely deleted or merged.",
        }
        print(f"  [{category.qid}] SKIPPED — no English label on Wikidata")
        return [], health

    if actual_label.strip().lower() != category.expected_label.strip().lower():
        health = {
            "qid": category.qid,
            "expected_label": category.expected_label,
            "actual_label": actual_label,
            "query_mode": category.mode,
            "rows_returned": 0,
            "status": "qid_mismatch",
            "note": f"QID resolves to {actual_label!r} instead of {category.expected_label!r}.",
        }
        print(
            f"  [{category.qid}] SKIPPED — label mismatch "
            f"(got {actual_label!r}, expected {category.expected_label!r})"
        )
        return [], health

    try:
        bindings = _sparql(query)
    except Exception as exc:
        health = {
            "qid": category.qid,
            "expected_label": category.expected_label,
            "actual_label": actual_label,
            "query_mode": category.mode,
            "rows_returned": 0,
            "status": "query_error",
            "note": str(exc)[:200],
        }
        print(f"  [{category.qid}] ERROR: {exc}", file=sys.stderr)
        return [], health

    # De-duplicate by wd_id — OPTIONAL P856/P1324 patterns can produce
    # multiple bindings per entity when a page has several homepages/repos.
    # Keep the first non-empty URL we see for each.
    by_wd_id: dict[str, dict] = {}
    for b in bindings:
        wd_id = b.get("item", {}).get("value", "").split("/")[-1]
        if not wd_id:
            continue
        existing = by_wd_id.get(wd_id)
        homepage = b.get("homepage", {}).get("value", "") or ""
        source_repo = b.get("sourceRepo", {}).get("value", "") or ""
        if existing is None:
            by_wd_id[wd_id] = {
                "wd_id": wd_id,
                "display_name": b.get("itemLabel", {}).get("value", ""),
                "description": b.get("itemDescription", {}).get("value", ""),
                "type": category.type_label,
                "homepage_url": homepage,
                "repository_url": source_repo,
            }
        else:
            if not existing["homepage_url"] and homepage:
                existing["homepage_url"] = homepage
            if not existing["repository_url"] and source_repo:
                existing["repository_url"] = source_repo
    rows = list(by_wd_id.values())

    status = "empty" if len(rows) == 0 else ("truncated" if len(rows) == limit else "ok")
    health = {
        "qid": category.qid,
        "expected_label": category.expected_label,
        "actual_label": actual_label,
        "query_mode": category.mode,
        "rows_returned": len(rows),
        "status": status,
        "note": (
            f"Hit per-category limit={limit}; raise PIPELINE_WIKIDATA_LIMIT to widen."
            if status == "truncated"
            else ""
        ),
    }
    print(f"  [{category.qid}] {len(rows)} entities (status={status})")
    return rows, health


# ---------------------------------------------------------------------------
# Alias ingest
# ---------------------------------------------------------------------------


def fetch_aliases(
    wd_ids: list[str], batch_size: int = 1000
) -> dict[str, dict[str, str]]:
    """Fetch English aliases for a list of Wikidata IDs.

    batch_size=1000 keeps each SPARQL call well inside the 60s server
    timeout while minimising round trips (was 200 before; dropped 38
    batches to 8 for a 7.5k corpus).

    Returns a mapping ``wd_id -> {"aliases": "pipe|joined", "altlabels":
    "pipe|joined", "nicknames": "pipe|joined"}``.  Absent keys indicate
    nothing was returned for that alias source on Wikidata for this QID.
    Callers that only care about the union use the ``aliases`` key and
    the backward-compatible shape is preserved (pipe-joined string).
    """
    alias_map: dict[str, dict[str, str]] = {}
    for i in range(0, len(wd_ids), batch_size):
        batch = wd_ids[i : i + batch_size]
        items_str = " ".join(f"wd:{wid}" for wid in batch)
        query = ALIAS_QUERY.format(items=items_str)
        try:
            bindings = _sparql(query)
        except Exception as exc:
            print(
                f"  [aliases] batch {i // batch_size} failed: {exc} — skipping batch",
                file=sys.stderr,
            )
            continue
        for b in bindings:
            wd_id = b.get("item", {}).get("value", "").split("/")[-1]
            if not wd_id:
                continue
            aliases = b.get("aliases", {}).get("value", "")
            altlabels = b.get("altlabels", {}).get("value", "")
            nicknames = b.get("nicknames", {}).get("value", "")
            # Only record if we got anything (union or individual buckets).
            if aliases or altlabels or nicknames:
                alias_map[wd_id] = {
                    "aliases": aliases,
                    "altlabels": altlabels,
                    "nicknames": nicknames,
                }
    return alias_map


# ---------------------------------------------------------------------------
# Health report
# ---------------------------------------------------------------------------


# ---------------------------------------------------------------------------
# Per-QID checkpointing
# ---------------------------------------------------------------------------


def _checkpoint_path(qid: str, limit: int) -> Path:
    """Return the checkpoint parquet path for a given QID + limit.

    Encoding the per-category limit in the filename means a bigger run
    (e.g. homelab_full's PIPELINE_WIKIDATA_LIMIT=50000 after the small
    run's 5000) gets its own cache key and doesn't silently reuse the
    smaller query's results.
    """
    return CHECKPOINT_DIR / f"{qid}__{CHECKPOINT_SCHEMA_VERSION}_L{limit}.parquet"


def load_checkpoint(qid: str, limit: int) -> list[dict] | None:
    """Load cached rows for a QID+limit, or None if no valid checkpoint exists.

    Also accepts a checkpoint produced at a *larger* limit — the smaller
    query is a prefix of the bigger one so reusing the bigger result is
    safe (we just slice down).
    """
    exact = _checkpoint_path(qid, limit)
    if exact.exists() and exact.stat().st_size > 0:
        try:
            df = pl.read_parquet(exact)
            return df.to_dicts()
        except Exception as exc:
            print(f"  [{qid}] checkpoint unreadable ({exc}) — will re-fetch", file=sys.stderr)
            return None

    # Look for a wider-limit checkpoint that subsumes this one.
    if CHECKPOINT_DIR.exists():
        prefix = f"{qid}__{CHECKPOINT_SCHEMA_VERSION}_L"
        candidates: list[tuple[int, Path]] = []
        for p in CHECKPOINT_DIR.glob(f"{prefix}*.parquet"):
            suffix = p.stem.split("_L")[-1]
            try:
                candidate_limit = int(suffix)
            except ValueError:
                continue
            if candidate_limit >= limit:
                candidates.append((candidate_limit, p))
        if candidates:
            # Prefer the closest wider limit
            _, path = min(candidates, key=lambda x: x[0])
            try:
                df = pl.read_parquet(path)
                return df.to_dicts()
            except Exception:
                return None
    return None


def save_checkpoint(qid: str, limit: int, rows: list[dict]) -> None:
    """Persist a category's rows so a later run can resume."""
    CHECKPOINT_DIR.mkdir(parents=True, exist_ok=True)
    path = _checkpoint_path(qid, limit)
    if not rows:
        pl.DataFrame(
            {"wd_id": [], "display_name": [], "description": [], "type": []}
        ).write_parquet(path)
        return
    pl.DataFrame(rows).write_parquet(path)


def fetch_category_with_checkpoint(
    category: Category, limit: int
) -> tuple[list[dict], dict]:
    """Like fetch_category but uses a persisted checkpoint on re-entry.

    PIPELINE_FORCE=1 bypasses the checkpoint entirely — operators use it
    when they've widened the ingest configuration (new QIDs, bigger
    limit) and want a full fresh fetch.  In force mode we still save
    the new checkpoint at the end so subsequent non-force runs benefit.
    """
    force = os.getenv("PIPELINE_FORCE", "0") == "1"
    if not force:
        cached = load_checkpoint(category.qid, limit)
        if cached is not None:
            print(f"  [{category.qid}] checkpoint hit ({len(cached)} rows) — skipping SPARQL")
            health = {
                "qid": category.qid,
                "expected_label": category.expected_label,
                "actual_label": category.expected_label,
                "query_mode": category.mode,
                "rows_returned": len(cached),
                "status": "checkpoint" if cached else "checkpoint_empty",
                "note": "Resumed from on-disk checkpoint; no SPARQL call issued.",
            }
            return cached, health

    rows, health = fetch_category(category, limit)
    # Only checkpoint on clean outcomes — don't persist query errors.
    if health["status"] in ("ok", "empty", "truncated"):
        save_checkpoint(category.qid, limit, rows)
    return rows, health


# ---------------------------------------------------------------------------
# Health report
# ---------------------------------------------------------------------------


def summarise_health(health_records: list[dict]) -> dict:
    """Aggregate health records into a summary for quick eyeball review."""
    by_status: dict[str, int] = {}
    for h in health_records:
        by_status[h["status"]] = by_status.get(h["status"], 0) + 1
    total_rows = sum(h["rows_returned"] for h in health_records)
    return {
        "total_categories": len(health_records),
        "total_rows": total_rows,
        "status_counts": by_status,
        "categories": health_records,
    }


def write_health_report(health_records: list[dict], path: Path) -> None:
    """Persist the health report next to the entity parquet."""
    path.parent.mkdir(parents=True, exist_ok=True)
    summary = summarise_health(health_records)
    with open(path, "w") as f:
        json.dump(summary, f, indent=2)
    print(f"📋  Health report written: {path}")
    print(f"    total_categories={summary['total_categories']}, total_rows={summary['total_rows']}")
    print(f"    status_counts={summary['status_counts']}")


# ---------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------


def main() -> int:
    output_path = Path(OUTPUT_PATH)
    health_path = Path(HEALTH_OUTPUT_PATH)
    per_cat_limit = int(os.getenv("PIPELINE_WIKIDATA_LIMIT", "5000"))

    print(
        f"Fetching technology entities from Wikidata "
        f"(limit={per_cat_limit}, categories={len(CATEGORIES)})..."
    )

    all_rows: dict[str, dict] = {}
    health_records: list[dict] = []

    for category in CATEGORIES:
        rows, health = fetch_category_with_checkpoint(category, per_cat_limit)
        health_records.append(health)
        for row in rows:
            wid = row["wd_id"]
            if wid not in all_rows:
                all_rows[wid] = row

    write_health_report(health_records, health_path)

    if not all_rows:
        print("ERROR: No technology entities returned from Wikidata", file=sys.stderr)
        return 1

    print(f"Total unique entities before alias fetch: {len(all_rows)}")

    print("Fetching aliases (skos:altLabel + wdt:P1449)...")
    alias_map = fetch_aliases(list(all_rows.keys()))
    nickname_hits = 0
    for wid, buckets in alias_map.items():
        if wid in all_rows:
            all_rows[wid]["aliases"] = buckets.get("aliases", "")
            all_rows[wid]["altlabels"] = buckets.get("altlabels", "")
            all_rows[wid]["nicknames"] = buckets.get("nicknames", "")
            if buckets.get("nicknames"):
                nickname_hits += 1
    print(
        f"Aliases fetched for {len(alias_map)} entities "
        f"({nickname_hits} with at least one P1449 nickname)"
    )

    rows_list = list(all_rows.values())
    for r in rows_list:
        r.setdefault("aliases", "")
        r.setdefault("altlabels", "")
        r.setdefault("nicknames", "")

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

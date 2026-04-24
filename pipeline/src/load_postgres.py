#!/usr/bin/env python3
"""Load resolved canonical entities from Parquet into PostgreSQL.

Idempotency
-----------
Entity + alias loading is skipped when the technology table row count already
matches the parquet row count (cheap O(1) check).  Pass --force to reload
entities unconditionally.

Edge loading (tech_adjacency) is ALWAYS performed regardless of entity-count
idempotency.  Edge parquets are produced by a separate pipeline stage and can
change without altering the entity count (e.g. new co-mention edges, updated
weights).  The edge upsert is idempotent (ON CONFLICT DO UPDATE), so running
it on every load is safe and cheap.

Environment variables
---------------------
  DATABASE_URL  Postgres connection URL
"""

import argparse
import os
import re
import sys
import unicodedata
from pathlib import Path

import polars as pl
import psycopg2
from psycopg2.extras import execute_values

import math

from classifier.constants import NO_ENTITY_ID, UNKNOWN_TECH_ENTITY_ID

ROOT_DIR = Path(__file__).resolve().parents[2]

# Mapping from Wikidata 'type' field to category_id in the category table.
WIKIDATA_TYPE_TO_CATEGORY = {
    "language": "languages",
    "library": "libraries",
    "framework": "backend",
    "database": "databases",
    "infrastructure": "infrastructure",
    "devops": "devops",
    "monitoring": "monitoring",
    "search": "search",
    "streaming": "streaming",
    "frontend": "frontend",
    "orchestration": "orchestration",
}
DATA_DIR = ROOT_DIR / "data"
SQL_DIR = ROOT_DIR / "services/entity-catalog/src/main/resources/db/migration"

DEFAULT_DB_URL = os.getenv(
    "DATABASE_URL", "postgresql://techpulse:techpulse@localhost:5432/techpulse"
)
SENTINEL_ENTITY_ROWS = (
    {
        "id": NO_ENTITY_ID,
        "name": "NO_ENTITY",
        "description": "Sentinel: mention is ordinary prose",
        "entity_type": "generic_word",
        "tech_relevance_score": 0.0,
        "source": "sentinel",
    },
    {
        "id": UNKNOWN_TECH_ENTITY_ID,
        "name": "UNKNOWN_TECH_ENTITY",
        "description": "Sentinel: real tech, not yet catalogued",
        "entity_type": "unknown",
        "tech_relevance_score": 0.8,
        "source": "sentinel",
    },
)
SENTINEL_ENTITY_IDS = {row["id"] for row in SENTINEL_ENTITY_ROWS}


def _log_normalize(value: float, log_max: float) -> float:
    """Log-normalize a popularity value to [0, 1].

    Uses log1p so that zero maps to 0 and the most popular entity maps to 1.
    This compresses the long tail of popularity distributions — the same
    approach used by large recommendation platforms to rank entity candidates
    by source-evidence strength without hardcoding any entity names.
    """
    if log_max <= 0 or value <= 0:
        return 0.0
    return min(1.0, math.log1p(value) / log_max)


def load_schema(conn) -> None:
    """Apply the baseline Flyway migration if the technology table does not exist."""
    with conn.cursor() as cur:
        cur.execute(
            "SELECT EXISTS ("
            "  SELECT FROM information_schema.tables WHERE table_name = 'technology'"
            ")"
        )
        if cur.fetchone()[0]:
            print("[load] technology table already exists — skipping baseline schema.")
            return

        baseline_sql = SQL_DIR / "V1__Baseline_Schema.sql"
        print(f"[load] applying baseline schema from {baseline_sql.name}")
        with open(baseline_sql) as f:
            cur.execute(f.read())
        conn.commit()


def postgres_entity_count(conn) -> int:
    with conn.cursor() as cur:
        cur.execute(
            "SELECT COUNT(*) FROM technology WHERE id <> ALL(%s)",
            (list(SENTINEL_ENTITY_IDS),),
        )
        return cur.fetchone()[0]


def is_current(conn, snapshot_path: Path) -> bool:
    """Return True if the Postgres entity count matches the parquet row count.

    Only gates entity+alias loading; edge loading runs regardless.
    """
    try:
        parquet_count = pl.scan_parquet(snapshot_path).select(pl.len()).collect()[0, 0]
    except Exception:
        return False
    pg_count = postgres_entity_count(conn)
    if pg_count == parquet_count:
        print(
            f"[load] {pg_count} rows in Postgres matches parquet ({parquet_count} rows). "
            "Skipping load. Use --force to reload."
        )
        return True
    print(f"[load] count mismatch — postgres={pg_count}, parquet={parquet_count}. Reloading.")
    return False


def load_edges(conn, edges_dir: Path, force: bool = False) -> None:
    """Load edge parquet files into tech_adjacency table."""
    if not edges_dir.exists():
        print(f"[load] edges directory not found: {edges_dir} — skipping edge load")
        return

    edge_files = list(edges_dir.glob("*_edges.parquet"))
    if not edge_files:
        print("[load] no edge parquet files found — skipping edge load")
        return

    all_edges: list[dict] = []
    for edge_file in edge_files:
        df = pl.read_parquet(edge_file)
        if df.shape[0] > 0:
            all_edges.extend(df.to_dicts())
            print(f"[load] read {df.shape[0]} edges from {edge_file.name}")

    if not all_edges:
        print("[load] no edges to load")
        return

    # On force runs, truncate the edge table first so stale edges from previous
    # pipeline runs (e.g. edges to low-quality entities that have since been
    # filtered out by the source_count gate) don't persist via GREATEST(weight).
    if force:
        with conn.cursor() as cur:
            cur.execute("TRUNCATE TABLE tech_adjacency")
            conn.commit()
        print("[load] force=True: truncated tech_adjacency for clean reload")

    # Get valid entity IDs to filter out dangling references
    with conn.cursor() as cur:
        cur.execute("SELECT id FROM technology")
        valid_ids = {row[0] for row in cur.fetchall()}

    valid_edges = [
        e for e in all_edges
        if e["from_entity_id"] in valid_ids and e["to_entity_id"] in valid_ids
    ]
    print(f"[load] {len(valid_edges)}/{len(all_edges)} edges have valid entity references")

    if not valid_edges:
        return

    with conn.cursor() as cur:
        print(f"[load] upserting {len(valid_edges)} edges into tech_adjacency")
        execute_values(
            cur,
            """
            INSERT INTO tech_adjacency (from_tech_id, to_tech_id, relation_type, weight)
            VALUES %s
            ON CONFLICT (from_tech_id, to_tech_id, relation_type)
            DO UPDATE SET weight = GREATEST(tech_adjacency.weight, EXCLUDED.weight)
            """,
            [
                (e["from_entity_id"], e["to_entity_id"], e["relation_type"], e["weight"])
                for e in valid_edges
            ],
        )
        conn.commit()
    print(f"[load] ✅ edges loaded into tech_adjacency")


def cleanup_stale_entities(conn, current_ids: set[str]) -> int:
    """Delete technology rows whose id is not in the current snapshot.

    Prevents stale entity_ids from prior pipeline runs polluting search /
    trending results.  FK cascade from technology_alias + tech_adjacency
    cleans up their orphaned rows automatically (see V1 schema).

    Returns the number of rows deleted.  Caller owns commit.
    """
    with conn.cursor() as cur:
        cur.execute("SELECT id FROM technology")
        existing = {row[0] for row in cur.fetchall()}
    stale = existing - current_ids
    if not stale:
        print(f"[load] no stale entities to clean (have {len(existing)})")
        return 0
    print(
        f"[load] cleaning {len(stale)} stale entity_ids "
        f"(keeping {len(current_ids)} from current snapshot)"
    )
    # Chunk the delete so the parameter list doesn't exceed Postgres limits.
    CHUNK = 5000
    stale_list = list(stale)
    deleted = 0
    with conn.cursor() as cur:
        for i in range(0, len(stale_list), CHUNK):
            batch = stale_list[i : i + CHUNK]
            cur.execute("DELETE FROM technology WHERE id = ANY(%s)", (batch,))
            deleted += cur.rowcount or 0
    print(f"[load] ✅ deleted {deleted} stale technology rows")
    return deleted


def load_entities_and_aliases(
    conn, snapshot_path: Path, alias_path: Path, cleanup_stale: bool = True
) -> None:
    """Upsert canonical entities and their aliases into Postgres.

    cleanup_stale=True removes any technology row whose id is not in the
    current snapshot.  Required when V9 UNIQUE(LOWER(name)) is in place
    because a fresh entity resolution can assign new entity_ids to the
    same canonical entity — without cleanup, the new row can't INSERT
    (would collide on LOWER(name) with the pre-existing row).

    Essentials that shouldn't disappear if a future Wikidata ingest
    misses them must be listed in data/seeds/curated_entities.yaml so
    they're always present in the snapshot.
    """
    print(f"[load] reading entities from {snapshot_path}")
    df_tech = pl.read_parquet(snapshot_path)

    # Deduplicate on entity_id — ON CONFLICT DO UPDATE fails if the same
    # conflict key appears twice in the same INSERT batch.
    #
    # SEEDED_ENTITY_IDS in resolve_entities forces certain canonical slugs
    # (kubernetes, postgresql, ...) to produce the same entity_id across
    # unrelated clusters.  When two clusters collide we want to keep the
    # one with the richest data — specifically with homepage_url and
    # repository_url populated (usually the curated cluster).  Sorting by
    # (has_urls, popularity_score) DESC before `keep="first"` achieves that.
    before = len(df_tech)
    sort_cols: list[pl.Expr] = []
    if "homepage_url" in df_tech.columns:
        sort_cols.append(
            (pl.col("homepage_url").fill_null("") != "").cast(pl.Int8).alias("_has_home")
        )
    if "repository_url" in df_tech.columns:
        sort_cols.append(
            (pl.col("repository_url").fill_null("") != "").cast(pl.Int8).alias("_has_repo")
        )
    if "popularity_score" in df_tech.columns:
        sort_cols.append(pl.col("popularity_score").fill_null(0.0).alias("_pop"))
    if sort_cols:
        df_tech = df_tech.with_columns(sort_cols).sort(
            [e.meta.output_name() for e in sort_cols], descending=True
        )
    # maintain_order=True is REQUIRED: without it, unique() doesn't honour the
    # sort order above and `keep="first"` becomes arbitrary.
    df_tech = df_tech.unique(subset=["entity_id"], keep="first", maintain_order=True)
    df_tech = df_tech.drop(
        [c for c in ("_has_home", "_has_repo", "_pop") if c in df_tech.columns]
    )
    if len(df_tech) < before:
        print(f"[load] deduplicated entity_snapshot: {before} → {len(df_tech)} rows")

    # Include popularity_score from the snapshot — it is the aggregate source-evidence
    # popularity signal summed across all source records in the entity cluster.
    # We log-normalize it so the most-popular entity gets quality_score=1.0 and
    # the long tail compresses gracefully.
    pop_col = "popularity_score" if "popularity_score" in df_tech.columns else None
    type_col = "type" if "type" in df_tech.columns else None
    canon_col = "canonical_name" if "canonical_name" in df_tech.columns else None
    homepage_col = "homepage_url" if "homepage_url" in df_tech.columns else None
    repo_col = "repository_url" if "repository_url" in df_tech.columns else None
    source_col = "primary_source" if "primary_source" in df_tech.columns else None
    tech_records = df_tech.select(
        [
            pl.col("entity_id").alias("id"),
            pl.col("display_name").alias("name"),
            pl.col("description"),
            *(
                [pl.col("popularity_score").fill_null(0.0).alias("popularity_score")]
                if pop_col
                else [pl.lit(0.0).alias("popularity_score")]
            ),
            *(
                [pl.col("type").fill_null("").alias("entity_type")]
                if type_col
                else [pl.lit("").alias("entity_type")]
            ),
            *(
                [pl.col("canonical_name").fill_null("").alias("canonical_name")]
                if canon_col
                else [pl.lit("").alias("canonical_name")]
            ),
            *(
                [pl.col("homepage_url").fill_null("").alias("homepage_url")]
                if homepage_col
                else [pl.lit("").alias("homepage_url")]
            ),
            *(
                [pl.col("repository_url").fill_null("").alias("repository_url")]
                if repo_col
                else [pl.lit("").alias("repository_url")]
            ),
            *(
                [pl.col("primary_source").fill_null("").alias("source")]
                if source_col
                else [pl.lit("").alias("source")]
            ),
        ]
    ).to_dicts()

    # Dedup by canonical name — entity resolution can produce multiple clusters
    # with the same display_name from different source combinations (e.g.
    # Wikidata "Swift" + GitHub "Swift" end up as separate clusters if Splink
    # blocking doesn't link them across sources). Prefer rows with populated
    # homepage_url / repository_url (usually the curated cluster), then the
    # highest-popularity cluster.
    def _rank(r: dict) -> tuple[int, int, float]:
        return (
            1 if r.get("homepage_url") else 0,
            1 if r.get("repository_url") else 0,
            float(r.get("popularity_score") or 0.0),
        )

    name_to_row: dict[str, dict] = {}
    for r in tech_records:
        key = r["name"].strip().lower()
        if key not in name_to_row or _rank(r) > _rank(name_to_row[key]):
            name_to_row[key] = r
    before_name_dedup = len(tech_records)
    tech_records = list(name_to_row.values())
    if len(tech_records) < before_name_dedup:
        print(f"[load] deduped by name: {before_name_dedup} → {len(tech_records)} entities")

    max_pop = max((r["popularity_score"] for r in tech_records), default=1.0)
    log_max = math.log1p(max_pop)

    # Stale cleanup FIRST — before the upsert — so old rows with different
    # entity_ids but matching LOWER(name) don't collide with the V9 unique
    # constraint during INSERT.  In a transaction, so a later failure rolls
    # back together with the DELETE.
    if cleanup_stale:
        current_ids = {r["id"] for r in tech_records} | SENTINEL_ENTITY_IDS
        cleanup_stale_entities(conn, current_ids)

    with conn.cursor() as cur:
        print(f"[load] upserting {len(tech_records)} technologies (max_popularity={max_pop:.1f})")
        has_entity_type = _table_has_column(cur, "technology", "entity_type")
        has_tech_relevance = _table_has_column(cur, "technology", "tech_relevance_score")
        has_source = _table_has_column(cur, "technology", "source")

        columns = [
            "id",
            "name",
            "description",
            "quality_score",
            "category_id",
            "canonical_name",
            "homepage_url",
            "repository_url",
        ]
        update_assignments = [
            "name           = EXCLUDED.name",
            "description    = EXCLUDED.description",
            "quality_score  = EXCLUDED.quality_score",
            "category_id    = COALESCE(EXCLUDED.category_id, technology.category_id)",
            "canonical_name = COALESCE(EXCLUDED.canonical_name, technology.canonical_name)",
            "homepage_url   = COALESCE(NULLIF(EXCLUDED.homepage_url, ''), technology.homepage_url)",
            "repository_url = COALESCE("
            "NULLIF(EXCLUDED.repository_url, ''), technology.repository_url)",
        ]
        if has_entity_type:
            columns.append("entity_type")
            update_assignments.append(
                "entity_type = COALESCE(EXCLUDED.entity_type, technology.entity_type)"
            )
        if has_tech_relevance:
            columns.append("tech_relevance_score")
            update_assignments.append("tech_relevance_score = EXCLUDED.tech_relevance_score")
        if has_source:
            columns.append("source")
            update_assignments.append(
                "source = COALESCE(NULLIF(EXCLUDED.source, ''), technology.source)"
            )

        def _tech_row_values(r: dict) -> tuple:
            values = [
                r["id"],
                r["name"],
                r.get("description"),
                _log_normalize(r["popularity_score"], log_max),
                WIKIDATA_TYPE_TO_CATEGORY.get(r.get("entity_type", ""), None),
                r.get("canonical_name") or None,
                r.get("homepage_url") or None,
                r.get("repository_url") or None,
            ]
            if has_entity_type:
                values.append(_snapshot_entity_type(r.get("entity_type", "")))
            if has_tech_relevance:
                values.append(_snapshot_tech_relevance_score(r))
            if has_source:
                values.append(r.get("source") or None)
            return tuple(values)

        execute_values(
            cur,
            f"""
            INSERT INTO technology
                ({", ".join(columns)})
            VALUES %s
            ON CONFLICT (id) DO UPDATE
                SET {", ".join(update_assignments)}
            """,
            [_tech_row_values(r) for r in tech_records],
        )

        print(f"[load] reading aliases from {alias_path}")
        df_alias = pl.read_parquet(alias_path)
        alias_records = df_alias.select(
            [pl.col("entity_id").alias("tech_id"), pl.col("alias")]
        ).to_dicts()

        # Filter aliases to only those whose tech_id survived the upsert —
        # the name-dedup above collapses clusters that share a lowercased
        # name, so some entity_aliases rows point to ids no longer in the
        # technology table and would trip the FK constraint.
        loaded_ids = {r["id"] for r in tech_records}
        valid_alias_records = [r for r in alias_records if r["tech_id"] in loaded_ids]
        dropped = len(alias_records) - len(valid_alias_records)
        if dropped:
            print(
                f"[load] dropped {dropped} alias rows referencing "
                f"name-deduped entity_ids"
            )

        print(f"[load] inserting {len(valid_alias_records)} technology aliases")
        execute_values(
            cur,
            "INSERT INTO technology_alias (tech_id, alias) VALUES %s ON CONFLICT DO NOTHING",
            [(r["tech_id"], r["alias"]) for r in valid_alias_records],
        )

        # Curated acronym aliases (data/seeds/curated_aliases.yaml).  These are
        # the FLOOR of dogfood-query coverage: hard-coded aws → Amazon Web
        # Services, k8s → Kubernetes, etc. Resolver-derived aliases AND
        # Wikidata P1449 (Stream B) layer on top via separate paths; this
        # one guarantees acronyms the user types match the canonical even
        # when Wikidata nicknames are sparse.
        # POC-1: ensure ~10 big tech brands are in the catalog even when
        # Wikidata's class-tree ingest doesn't cover them (Meta Platforms /
        # Apple Inc. / Anthropic / OpenAI / …). Runs BEFORE curated_aliases
        # so those brand ids are in loaded_ids by the time alias lookups fire.
        curated_ids = _load_curated_technologies(cur)
        loaded_ids.update(curated_ids)
        _load_curated_aliases(cur, loaded_ids)

    conn.commit()


def _curated_seed_dir() -> Path:
    # Seeds live OUTSIDE /app/data in the pipeline container (that path is
    # PVC-mounted and shadows image-baked files); resolve via env var.
    return Path(os.getenv("TECHPULSE_SEEDS_DIR") or (
        Path(__file__).resolve().parents[2] / "data" / "seeds"
    ))


def _slugify_canonical_name(text: str | None) -> str:
    value = unicodedata.normalize("NFKD", str(text or ""))
    value = "".join(char for char in value if not unicodedata.combining(char))
    value = value.lower()
    value = value.replace("&", " and ")
    value = value.replace("+", " plus ")
    value = value.replace("#", " sharp ")
    value = value.replace("/", " ")
    value = value.replace(".", " ")
    value = value.replace("_", " ")
    value = value.replace("-", " ")
    value = re.sub(r"[^a-z0-9]+", " ", value)
    return " ".join(value.split()).replace(" ", "-")


def _snapshot_entity_type(value: str | None) -> str:
    normalized = (value or "").strip().lower()
    if normalized == "language":
        return "programming_language"
    if normalized in {
        "programming_language",
        "framework",
        "database",
        "company",
        "service",
        "tool",
        "library",
        "concept",
        "generic_word",
        "unknown",
    }:
        return normalized
    return "unknown"


def _snapshot_tech_relevance_score(row: dict) -> float:
    source = (row.get("source") or "").strip().lower()
    kind = (row.get("entity_type") or "").strip().lower()
    if source == "curated_bootstrap":
        return 0.85
    if kind in {"package", "library"}:
        return 0.75
    if source == "github":
        return 0.65
    if source == "wikidata":
        return 0.65
    return 0.5


def _table_has_column(cur, table_name: str, column_name: str) -> bool:
    if not (hasattr(cur, "execute") and hasattr(cur, "fetchone")):
        return False
    cur.execute(
        """
        SELECT EXISTS (
            SELECT FROM information_schema.columns
            WHERE table_name = %s AND column_name = %s
        )
        """,
        (table_name, column_name),
    )
    row = cur.fetchone()
    return bool(row and row[0])


def _upsert_sentinel_entities(conn) -> None:
    """Ensure MentionClassifier decision labels exist but cannot surface."""
    with conn.cursor() as cur:
        has_canonical_name = _table_has_column(cur, "technology", "canonical_name")
        has_entity_type = _table_has_column(cur, "technology", "entity_type")
        has_tech_relevance = _table_has_column(cur, "technology", "tech_relevance_score")
        has_source = _table_has_column(cur, "technology", "source")
        has_suppressed_at = _table_has_column(cur, "technology", "suppressed_at")

        columns = ["id", "name", "description", "quality_score"]
        update_assignments = [
            "name = EXCLUDED.name",
            "description = EXCLUDED.description",
            "quality_score = EXCLUDED.quality_score",
        ]
        if has_canonical_name:
            columns.append("canonical_name")
            update_assignments.append("canonical_name = EXCLUDED.canonical_name")
        if has_entity_type:
            columns.append("entity_type")
            update_assignments.append("entity_type = EXCLUDED.entity_type")
        if has_tech_relevance:
            columns.append("tech_relevance_score")
            update_assignments.append("tech_relevance_score = EXCLUDED.tech_relevance_score")
        if has_source:
            columns.append("source")
            update_assignments.append("source = EXCLUDED.source")
        if has_suppressed_at:
            columns.append("suppressed_at")
            update_assignments.append(
                "suppressed_at = COALESCE(technology.suppressed_at, EXCLUDED.suppressed_at)"
            )

        def _technology_values(row: dict) -> tuple:
            values = [row["id"], row["name"], row["description"], 0.0]
            if has_canonical_name:
                values.append(_slugify_canonical_name(row["name"]))
            if has_entity_type:
                values.append(row["entity_type"])
            if has_tech_relevance:
                values.append(row["tech_relevance_score"])
            if has_source:
                values.append(row["source"])
            if has_suppressed_at:
                values.append("1970-01-01T00:00:00Z")
            return tuple(values)

        execute_values(
            cur,
            f"""
            INSERT INTO technology ({", ".join(columns)})
            VALUES %s
            ON CONFLICT (id) DO UPDATE
                SET {", ".join(update_assignments)}
            """,
            [_technology_values(row) for row in SENTINEL_ENTITY_ROWS],
        )

        has_alias_source = _table_has_column(cur, "technology_alias", "source")
        has_alias_kind = _table_has_column(cur, "technology_alias", "alias_kind")
        has_match_policy = _table_has_column(cur, "technology_alias", "match_policy")
        has_surfaceable = _table_has_column(cur, "technology_alias", "surfaceable")
        has_review_status = _table_has_column(cur, "technology_alias", "review_status")

        alias_columns = ["tech_id", "alias"]
        alias_update_assignments: list[str] = []
        if has_alias_source:
            alias_columns.append("source")
            alias_update_assignments.append("source = EXCLUDED.source")
        if has_alias_kind:
            alias_columns.append("alias_kind")
            alias_update_assignments.append("alias_kind = EXCLUDED.alias_kind")
        if has_match_policy:
            alias_columns.append("match_policy")
            alias_update_assignments.append("match_policy = EXCLUDED.match_policy")
        if has_surfaceable:
            alias_columns.append("surfaceable")
            alias_update_assignments.append("surfaceable = EXCLUDED.surfaceable")
        if has_review_status:
            alias_columns.append("review_status")
            alias_update_assignments.append("review_status = EXCLUDED.review_status")

        def _alias_values(row: dict) -> tuple:
            values = [row["id"], row["name"]]
            if has_alias_source:
                values.append("sentinel")
            if has_alias_kind:
                values.append("generated")
            if has_match_policy:
                values.append("never_surface")
            if has_surfaceable:
                values.append(False)
            if has_review_status:
                values.append("approved")
            return tuple(values)

        alias_conflict = "DO NOTHING"
        if alias_update_assignments:
            alias_conflict = "DO UPDATE SET " + ", ".join(alias_update_assignments)
        execute_values(
            cur,
            f"""
            INSERT INTO technology_alias ({", ".join(alias_columns)})
            VALUES %s
            ON CONFLICT (tech_id, alias) {alias_conflict}
            """,
            [_alias_values(row) for row in SENTINEL_ENTITY_ROWS],
        )
    conn.commit()
    print(f"[load] upserted {len(SENTINEL_ENTITY_ROWS)} sentinel entities")


def _load_curated_technologies(cur) -> set[str]:
    """Read data/seeds/curated_technologies.yaml and upsert guaranteed tech rows.

    Aliases go in with ``match_policy='body_allowed'`` and
    ``review_status='approved'`` so the gateway's structural short-canonical
    demotion does NOT fire — these are hand-curated brands we've explicitly
    vouched for as tech entities.

    Curated rows get ``quality_score=0.85``: roughly "hand-vouched tech brand,
    high confidence" without claiming the source-evidence maximum reserved for
    the strongest measured ingest clusters.
    """
    import yaml  # lazy import — only needed here

    curated_tech_quality_score = 0.85
    curated_path = _curated_seed_dir() / "curated_technologies.yaml"
    if not curated_path.exists():
        print(f"[load] curated_technologies.yaml not found at {curated_path} — skipping")
        return set()

    try:
        doc = yaml.safe_load(curated_path.read_text()) or {}
    except Exception as exc:  # noqa: BLE001
        print(f"[load] WARNING: failed to parse curated_technologies.yaml: {exc}")
        return set()

    entries = doc.get("technologies") or []
    if not entries:
        return set()

    # If Wikidata (or another upstream) already created a technology row
    # whose lower(name) or canonical_name matches a seed entry, reuse its id
    # rather than inserting a duplicate. A second INSERT collides on the
    # `uq_technology_lower_name` unique constraint and the whole load step
    # fails.
    existing_tech_lookup: dict[str, str] = {}
    if hasattr(cur, "execute") and hasattr(cur, "fetchall"):
        try:
            cur.execute(
                "SELECT id, name, canonical_name FROM technology "
                "WHERE lower(name) = ANY(%s) OR canonical_name = ANY(%s)",
                (
                    [
                        (entry.get("canonical_name") or "").strip().lower()
                        for entry in entries
                        if entry.get("canonical_name")
                    ],
                    [
                        _slugify_canonical_name(entry.get("canonical_name") or "")
                        for entry in entries
                        if entry.get("canonical_name")
                    ],
                ),
            )
            for existing_id, name, canonical_name in cur.fetchall() or []:
                if name:
                    existing_tech_lookup[name.lower()] = existing_id
                if canonical_name:
                    existing_tech_lookup[canonical_name] = existing_id
        except Exception as exc:  # noqa: BLE001
            print(f"[load] curated_technologies: existing-row lookup failed: {exc}")

    tech_rows: list[tuple[str, str, str, str | None, str | None, float, str]] = []
    alias_rows: list[tuple[str, str, str, str, str, bool, str]] = []
    seen_aliases: set[tuple[str, str]] = set()
    tech_ids: set[str] = set()
    for entry in entries:
        canonical = (entry.get("canonical_name") or "").strip()
        slug = _slugify_canonical_name(canonical)
        if not canonical or not slug:
            continue
        # Prefer an existing tech_id if the catalog already has this entity
        # (Wikidata ingest may have landed it under a different slug).
        tech_id = (
            existing_tech_lookup.get(canonical.lower())
            or existing_tech_lookup.get(slug)
            or slug
        )
        tech_ids.add(tech_id)

        # Only create a new technology row when none exists yet. For rows
        # the catalog already has, we leave name/canonical_name/description
        # untouched and just layer aliases on top.
        if tech_id == slug and tech_id not in existing_tech_lookup.values():
            tech_rows.append(
                (
                    tech_id,
                    slug,
                    canonical,
                    (entry.get("description") or "").strip() or None,
                    (entry.get("homepage_url") or "").strip() or None,
                    curated_tech_quality_score,
                    (entry.get("entity_type") or "unknown").strip() or "unknown",
                )
            )
        for alias in entry.get("aliases") or []:
            alias_text = str(alias).strip()
            if not alias_text:
                continue
            key = (tech_id, alias_text)
            if key in seen_aliases:
                continue
            seen_aliases.add(key)
            alias_rows.append(
                (
                    tech_id,
                    alias_text,
                    "curated_bootstrap",
                    "canonical",
                    "body_allowed",
                    True,
                    "approved",
                )
            )

    if not tech_rows and not alias_rows:
        return tech_ids

    has_tech_source = _table_has_column(cur, "technology", "source")
    has_entity_type = _table_has_column(cur, "technology", "entity_type")
    has_tech_relevance = _table_has_column(cur, "technology", "tech_relevance_score")

    if tech_rows:
        columns = [
            "id",
            "canonical_name",
            "name",
            "description",
            "homepage_url",
            "quality_score",
        ]
        update_assignments = [
            "canonical_name = EXCLUDED.canonical_name",
            "name           = EXCLUDED.name",
            "description    = COALESCE(technology.description, EXCLUDED.description)",
            "homepage_url   = EXCLUDED.homepage_url",
            "quality_score  = EXCLUDED.quality_score",
        ]
        if has_tech_source:
            columns.append("source")
            update_assignments.append("source = EXCLUDED.source")
        if has_entity_type:
            columns.append("entity_type")
            update_assignments.append("entity_type = EXCLUDED.entity_type")
        if has_tech_relevance:
            columns.append("tech_relevance_score")
            update_assignments.append("tech_relevance_score = EXCLUDED.tech_relevance_score")

        def _curated_tech_values(row: tuple) -> tuple:
            values = list(row[:6])
            if has_tech_source:
                values.append("curated_bootstrap")
            if has_entity_type:
                values.append(row[6])
            if has_tech_relevance:
                values.append(curated_tech_quality_score)
            return tuple(values)

        execute_values(
            cur,
            f"""
            INSERT INTO technology
                ({", ".join(columns)})
            VALUES %s
            ON CONFLICT (id) DO UPDATE
                SET {", ".join(update_assignments)}
            """,
            [_curated_tech_values(row) for row in tech_rows],
        )

    if alias_rows:
        execute_values(
            cur,
            """
            INSERT INTO technology_alias
                (tech_id, alias, source, alias_kind, match_policy, surfaceable, review_status)
            VALUES %s
            ON CONFLICT (tech_id, alias) DO UPDATE
                SET source        = EXCLUDED.source,
                    alias_kind    = EXCLUDED.alias_kind,
                    match_policy  = EXCLUDED.match_policy,
                    surfaceable   = EXCLUDED.surfaceable,
                    review_status = EXCLUDED.review_status
            """,
            alias_rows,
        )

    print(
        f"[load] upserted {len(tech_rows)} new curated technologies and "
        f"{len(alias_rows)} curated aliases from {curated_path.name} "
        f"(total ids touched: {len(tech_ids)})"
    )
    return tech_ids


def _load_curated_aliases(cur, loaded_ids: set) -> None:
    """Read data/seeds/curated_aliases.yaml and insert (tech_id, alias) rows.

    Matches each YAML canonical name against technology.name (display) or
    technology.canonical_name (slug) case-insensitively. Raises if any
    curated alias canonical is absent from the loaded technology set so seed
    coverage regressions cannot pass silently.
    """
    import yaml  # lazy import — only needed here
    from pathlib import Path

    # Seeds live OUTSIDE /app/data in the pipeline container (that path is
    # PVC-mounted and shadows image-baked files); resolve via env var.
    seeds_dir = Path(os.getenv("TECHPULSE_SEEDS_DIR") or (
        Path(__file__).resolve().parents[2] / "data" / "seeds"
    ))
    curated_path = seeds_dir / "curated_aliases.yaml"
    if not curated_path.exists():
        print(f"[load] curated_aliases.yaml not found at {curated_path} — skipping")
        return

    try:
        doc = yaml.safe_load(curated_path.read_text()) or {}
    except Exception as exc:  # noqa: BLE001
        print(f"[load] WARNING: failed to parse curated_aliases.yaml: {exc}")
        return

    entries = doc.get("aliases") or []
    if not entries:
        return

    rows = []
    missed = []
    for entry in entries:
        canonical = (entry.get("canonical") or "").strip()
        if not canonical:
            continue
        slug = canonical.lower().replace(" ", "-")
        # Three-tier match, most-specific-first:
        #  1. exact display name (lower)
        #  2. exact canonical slug
        #  3. canonical slug + "-*" prefix match — handles the case where
        #     resolve_entities appended a parenthetical acronym to the slug,
        #     e.g. curated "Amazon Web Services" → alpha canonical
        #     "amazon-web-services-aws" (Name: "Amazon Web Services (AWS)").
        #     Prefix on the slug avoids LIKE wildcards bleeding into unrelated
        #     entities as long as the curated canonical is a full prefix.
        cur.execute(
            """
            SELECT id FROM technology
            WHERE lower(name) = lower(%s)
               OR canonical_name = %s
               OR canonical_name LIKE %s
            ORDER BY (lower(name) = lower(%s)) DESC,
                     (canonical_name = %s) DESC,
                     length(canonical_name) ASC
            LIMIT 1
            """,
            (canonical, slug, slug + "-%", canonical, slug),
        )
        row = cur.fetchone()
        if not row:
            missed.append(canonical)
            continue
        tech_id = row[0]
        if tech_id not in loaded_ids:
            missed.append(f"{canonical} (not in loaded set)")
            continue
        for alias in entry.get("aliases") or []:
            if alias and alias.strip():
                rows.append((tech_id, alias.strip()))

    if missed:
        raise RuntimeError(
            f"curated_aliases.yaml references {len(missed)} canonical(s) not in "
            f"the loaded technology catalog (examples: {missed[:5]}). Add matching "
            "entries to curated_technologies.yaml or fix the alias canonical names."
        )

    if rows:
        execute_values(
            cur,
            "INSERT INTO technology_alias (tech_id, alias) VALUES %s ON CONFLICT DO NOTHING",
            rows,
        )
        print(f"[load] inserted {len(rows)} curated alias rows from {curated_path.name}")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Load TechPulse entity snapshot into Postgres")
    parser.add_argument(
        "--snapshot", default=str(DATA_DIR / "entity_snapshot.parquet")
    )
    parser.add_argument(
        "--aliases", default=str(DATA_DIR / "entity_aliases.parquet")
    )
    parser.add_argument("--db-url", default=DEFAULT_DB_URL)
    parser.add_argument(
        "--force",
        action="store_true",
        help="Reload even if entity counts already match",
    )
    parser.add_argument(
        "--no-cleanup-stale",
        dest="cleanup_stale",
        action="store_false",
        default=True,
        help=(
            "Do NOT delete technology rows whose id is not in the current snapshot. "
            "Use only when V9 unique constraint has been dropped, otherwise fresh "
            "resolution collisions will fail INSERT."
        ),
    )
    args = parser.parse_args(argv)

    snapshot_path = Path(args.snapshot)
    alias_path = Path(args.aliases)

    if not snapshot_path.exists():
        print(f"[load] ERROR: snapshot not found: {snapshot_path}", file=sys.stderr)
        return 1
    if not alias_path.exists():
        print(f"[load] ERROR: aliases not found: {alias_path}", file=sys.stderr)
        return 1

    try:
        conn = psycopg2.connect(args.db_url)
        load_schema(conn)

        # Entities + aliases: skip if count matches (unless --force).
        if args.force or not is_current(conn, snapshot_path):
            load_entities_and_aliases(
                conn, snapshot_path, alias_path, cleanup_stale=args.cleanup_stale
            )
        _upsert_sentinel_entities(conn)

        # Edges: ALWAYS upsert — edge parquets change independently of entity count.
        load_edges(conn, DATA_DIR / "edges", force=args.force)

        print("[load] complete.")
        return 0

    except Exception as exc:
        print(f"[load] ERROR: {exc}", file=sys.stderr)
        return 1
    finally:
        if "conn" in dir() and not conn.closed:
            conn.close()


if __name__ == "__main__":
    sys.exit(main())

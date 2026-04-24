#!/usr/bin/env python3
"""
Build (or refresh) the MeiliSearch technology index from the Postgres technology table.

Idempotency guard
-----------------
The index is only built (or updated) when one of the following is true:
  - The "technologies" index does not exist in MeiliSearch.
  - The document count in MeiliSearch differs from the entity count in Postgres.
  - --force is passed explicitly.

This means a re-run of the full pipeline is safe: if MeiliSearch already
reflects the latest entity snapshot, the step exits in < 1 second.

MeiliSearch unavailability is treated as a non-fatal warning: the pipeline
continues and full-text search falls back to the Postgres LIKE path.

Environment variables
---------------------
  MEILI_URL          MeiliSearch base URL (default: http://localhost:7700)
  MEILI_MASTER_KEY   MeiliSearch master key (default: empty / no auth)
  DATABASE_URL       Postgres URL

Usage
-----
  python build_search_index.py [--force] [--dry-run]
  python build_search_index.py --meili-url http://meilisearch:7700
"""

from __future__ import annotations

import argparse
import os
import sys

import meilisearch
import meilisearch.errors
import psycopg2
from psycopg2.extras import RealDictCursor

from classifier.constants import NO_ENTITY_ID, UNKNOWN_TECH_ENTITY_ID

DEFAULT_DB_URL = os.getenv(
    "DATABASE_URL", "postgresql://techpulse:techpulse@localhost:5432/techpulse"
)
DEFAULT_MEILI_URL = os.getenv("MEILI_URL", "http://localhost:7700")
DEFAULT_MEILI_KEY = os.getenv("MEILI_MASTER_KEY", "")
INDEX_NAME = "technologies"
BATCH_SIZE = 1000
SENTINEL_ENTITY_IDS = (NO_ENTITY_ID, UNKNOWN_TECH_ENTITY_ID)


def postgres_entity_count(conn) -> int:
    with conn.cursor() as cur:
        cur.execute(
            """
            SELECT COUNT(*)
            FROM technology
            WHERE id <> ALL(%s)
            """,
            (list(SENTINEL_ENTITY_IDS),),
        )
        return cur.fetchone()[0]


def meili_document_count(client: meilisearch.Client) -> int:
    """Return the current document count in the index, or -1 if the index does not exist."""
    try:
        return client.index(INDEX_NAME).get_stats().number_of_documents
    except meilisearch.errors.MeilisearchApiError as e:
        if "not found" in str(e).lower() or "index_not_found" in str(e).lower():
            return -1
        raise


def load_entities(conn) -> list[dict]:
    with conn.cursor(cursor_factory=RealDictCursor) as cur:
        cur.execute(
            """
            SELECT
                t.id,
                t.name,
                COALESCE(t.description, '')   AS description,
                COALESCE(t.quality_score, 0.0) AS quality_score,
                COALESCE(t.category_id, '')   AS category,
                COALESCE(string_agg(ta.alias, ' '), '') AS aliases
            FROM technology t
            LEFT JOIN technology_alias ta ON ta.tech_id = t.id
            WHERE t.id <> ALL(%s)
            GROUP BY t.id, t.name, t.description, t.quality_score, t.category_id
            ORDER BY t.quality_score DESC NULLS LAST
            """,
            (list(SENTINEL_ENTITY_IDS),),
        )
        return [dict(row) for row in cur.fetchall()]


def configure_index(index: meilisearch.index.Index) -> None:
    index.update_settings(
        {
            "searchableAttributes": ["name", "aliases", "description", "category"],
            "filterableAttributes": ["category"],
            "sortableAttributes": ["quality_score"],
            "rankingRules": [
                "words",
                "typo",
                "proximity",
                "attribute",
                "sort",
                "exactness",
            ],
        }
    )


def index_entities(client: meilisearch.Client, entities: list[dict], dry_run: bool) -> None:
    if dry_run:
        print(f"[search-index] --dry-run: would index {len(entities)} entities.")
        return

    # Ensure the index exists (create is idempotent when primaryKey matches).
    try:
        client.create_index(INDEX_NAME, {"primaryKey": "id"})
    except meilisearch.errors.MeilisearchApiError as e:
        if "already_exists" not in str(e).lower() and "already exists" not in str(e).lower():
            raise

    index = client.index(INDEX_NAME)
    configure_index(index)

    total = len(entities)
    for start in range(0, total, BATCH_SIZE):
        batch = entities[start : start + BATCH_SIZE]
        task = index.add_documents(batch)
        end = min(start + BATCH_SIZE, total)
        print(f"[search-index] queued {start + 1}–{end}/{total} (task uid={task.task_uid})")

    print(f"[search-index] {total} entities queued. MeiliSearch is indexing asynchronously.")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Build MeiliSearch technology index")
    parser.add_argument("--force", action="store_true", help="Rebuild even if index is current")
    parser.add_argument("--dry-run", action="store_true", help="Check only, do not write")
    parser.add_argument("--db-url", default=DEFAULT_DB_URL)
    parser.add_argument("--meili-url", default=DEFAULT_MEILI_URL)
    parser.add_argument("--meili-key", default=DEFAULT_MEILI_KEY)
    args = parser.parse_args(argv)

    # ------------------------------------------------------------------
    # MeiliSearch connectivity check — non-fatal if unavailable.
    # ------------------------------------------------------------------
    try:
        client = meilisearch.Client(args.meili_url, args.meili_key or None)
        client.health()
    except Exception as exc:
        print(
            f"[search-index] WARNING: MeiliSearch unreachable at {args.meili_url}: {exc}",
            file=sys.stderr,
        )
        print(
            "[search-index] Skipping index build — full-text search falls back to LIKE queries.",
            file=sys.stderr,
        )
        return 0  # Non-fatal: pipeline continues.

    conn = psycopg2.connect(args.db_url)
    try:
        pg_count = postgres_entity_count(conn)
        print(f"[search-index] Postgres entity count : {pg_count}")

        if pg_count == 0:
            print("[search-index] No entities in Postgres — skipping index build.")
            return 0

        idx_count = meili_document_count(client)
        if idx_count < 0:
            print("[search-index] Index does not exist yet.")
        else:
            print(f"[search-index] MeiliSearch document count: {idx_count}")

        # ------------------------------------------------------------------
        # Idempotency gate: skip if index is already current.
        # ------------------------------------------------------------------
        if not args.force and idx_count == pg_count:
            print(
                "[search-index] Index is current "
                f"({idx_count} docs = {pg_count} entities). Skipping build."
            )
            return 0

        print(
            f"[search-index] Building index '{INDEX_NAME}' "
            f"(pg={pg_count}, idx={idx_count if idx_count >= 0 else 'missing'}) …"
        )
        entities = load_entities(conn)
        index_entities(client, entities, dry_run=args.dry_run)
        return 0

    except Exception as exc:
        print(f"[search-index] ERROR: {exc}", file=sys.stderr)
        return 1
    finally:
        conn.close()


if __name__ == "__main__":
    sys.exit(main())

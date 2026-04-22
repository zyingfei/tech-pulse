#!/usr/bin/env python3
"""Extract semantically_related edges from technology_embedding via pgvector top-K.

For each entity that has an embedding in ``technology_embedding``, compute the
top-K nearest neighbours via pgvector cosine distance (``<=>``) and upsert each
``(source → neighbour)`` pair as a ``semantically_related`` row in
``tech_adjacency``.

Design notes
------------
* Direct DB upsert (no intermediate parquet). Runs in a new ``enrich`` stage
  of ``prefect_pipeline.py`` so it sits strictly between ``load`` (which
  populates ``technology``) and ``features``. Embeddings are produced in
  Stage 6 (``train``) by ``compute_embeddings.py``; when ``PIPELINE_TRAIN=0``
  the embedding table MAY be empty — this script logs and exits 0.
* ``ON CONFLICT … DO UPDATE SET weight = GREATEST(…)`` — never degrades an
  edge that may already exist from another source (e.g.
  ``commonly_mentioned_with`` from the co-mention extractor).
* Safety caps:
    - No self-edges (``t1.id != t2.id``).
    - Cap at K=10 neighbours per source entity (``SEMANTIC_EDGE_TOP_K``).
    - Hard upper bound of 300 000 total rows (``SEMANTIC_EDGE_MAX_ROWS``):
      the script refuses to run if ``rowcount(technology_embedding) * K``
      would exceed this, since the LATERAL subquery would produce an
      equivalent number of candidate rows.
    - Threshold ``SEMANTIC_EDGE_THRESHOLD`` (default 0.7) — keep only edges
      with cosine similarity ≥ threshold.

Stream A (V16 migration) owns adding a ``suppressed_at TIMESTAMPTZ`` column
to ``technology`` for phantom-entity suppression. This script probes for
that column at runtime and, when present, filters suppressed technologies
out of both sides of the LATERAL join. Until V16 lands the filter is simply
omitted — see the TODO below.

Note on ``source`` column: the original plan mentioned writing
``source='embedding'`` but ``tech_adjacency`` has no such column today —
source provenance is encoded via ``relation_type`` (``semantically_related``
is only produced by this script). If a ``source`` column is added later,
extend the INSERT here.

Usage
-----
    python -m pipeline.src.extract_semantic_edges [--db-url URL] [--dry-run]

Environment
-----------
    DATABASE_URL                Postgres URL (default: local compose)
    SEMANTIC_EDGE_TOP_K         int, default 10
    SEMANTIC_EDGE_THRESHOLD     float, default 0.7
    SEMANTIC_EDGE_MAX_ROWS      int, default 300000
"""

from __future__ import annotations

import argparse
import os
import sys
from typing import Iterable

import psycopg2
from psycopg2.extras import execute_values

DEFAULT_DB_URL = os.getenv(
    "DATABASE_URL", "postgresql://techpulse:techpulse@localhost:5432/techpulse"
)

DEFAULT_TOP_K = 10
# 0.55 default based on empirical probe: all-MiniLM-L6-v2 produces
# cosine similarities mostly in [0.3, 0.8] even for closely-related
# tech. Initial 0.7 target yielded only ~10 edges across 8,956 entities.
# 0.55 gives materially richer recall while still filtering true noise.
DEFAULT_THRESHOLD = 0.55
DEFAULT_MAX_ROWS = 300_000


# ---------------------------------------------------------------------------
# Helpers
# ---------------------------------------------------------------------------


def _env_int(name: str, default: int) -> int:
    raw = os.getenv(name)
    if raw is None or raw == "":
        return default
    try:
        return int(raw)
    except ValueError as exc:
        raise ValueError(f"{name} must be an int, got {raw!r}") from exc


def _env_float(name: str, default: float) -> float:
    raw = os.getenv(name)
    if raw is None or raw == "":
        return default
    try:
        return float(raw)
    except ValueError as exc:
        raise ValueError(f"{name} must be a float, got {raw!r}") from exc


def count_embeddings(conn) -> int:
    """Return number of rows in technology_embedding."""
    with conn.cursor() as cur:
        cur.execute("SELECT COUNT(*) FROM technology_embedding")
        row = cur.fetchone()
    return int(row[0]) if row else 0


def has_suppressed_at_column(conn) -> bool:
    """Return True iff technology.suppressed_at exists (Stream A / V16).

    We probe the schema rather than hard-coding presence, so this script
    works both before and after V16 lands.
    """
    with conn.cursor() as cur:
        cur.execute(
            """
            SELECT 1
            FROM information_schema.columns
            WHERE table_name = 'technology'
              AND column_name = 'suppressed_at'
            """
        )
        return cur.fetchone() is not None


def build_select_sql(top_k: int, threshold: float, filter_suppressed: bool) -> str:
    """Build the pgvector top-K SELECT.

    The LATERAL subquery runs once per source entity and returns the top-K
    closest neighbours by cosine distance (``<=>``). The outer WHERE filters
    to similarity ≥ threshold.

    Parameters
    ----------
    top_k:
        Number of neighbours per source entity (used verbatim; NOT a SQL param
        because pgvector LIMIT inside LATERAL does not accept bind parameters
        as neatly on every driver). Caller must validate.
    threshold:
        Cosine similarity floor (0.0 – 1.0). Used in the outer WHERE.
    filter_suppressed:
        When True, adds ``AND tX.suppressed_at IS NULL`` to each side.
    """
    suppress_t1 = "AND t1.suppressed_at IS NULL" if filter_suppressed else ""
    suppress_t2 = "AND t2.suppressed_at IS NULL" if filter_suppressed else ""
    # NOTE: top_k is int-validated by the caller so f-string interpolation
    # here is safe against SQL-injection. Threshold is bound as a parameter.
    return f"""
        SELECT t1.id AS from_id,
               t2_e2.id AS to_id,
               1 - t2_e2.distance AS similarity
        FROM technology t1
        JOIN technology_embedding e1 ON e1.tech_id = t1.id
        CROSS JOIN LATERAL (
            SELECT t2.id,
                   e1.embedding <=> e2.embedding AS distance
            FROM technology t2
            JOIN technology_embedding e2 ON e2.tech_id = t2.id
            WHERE t2.id <> t1.id
              {suppress_t2}
            ORDER BY e1.embedding <=> e2.embedding
            LIMIT {top_k}
        ) t2_e2
        WHERE 1 - t2_e2.distance >= %s
          {suppress_t1}
    """


def upsert_semantic_edges(
    conn,
    rows: Iterable[tuple[str, str, float]],
    *,
    batch_size: int = 1000,
) -> int:
    """Upsert ``(from_id, to_id, similarity)`` rows as ``semantically_related`` edges.

    Uses ``ON CONFLICT … DO UPDATE SET weight = GREATEST(…)`` so edges already
    written by another extractor (e.g. ``commonly_mentioned_with``) are never
    degraded — the stored weight is always the maximum seen for that
    ``(from, to, relation_type)`` tuple.

    Returns the number of rows submitted.
    """
    buf: list[tuple[str, str, float]] = []
    total = 0

    def _flush() -> None:
        nonlocal buf, total
        if not buf:
            return
        with conn.cursor() as cur:
            execute_values(
                cur,
                """
                INSERT INTO tech_adjacency (from_tech_id, to_tech_id, relation_type, weight)
                VALUES %s
                ON CONFLICT (from_tech_id, to_tech_id, relation_type)
                DO UPDATE SET weight = GREATEST(tech_adjacency.weight, EXCLUDED.weight)
                """,
                [(f, t, "semantically_related", w) for f, t, w in buf],
            )
        conn.commit()
        total += len(buf)
        buf = []

    for row in rows:
        buf.append(row)
        if len(buf) >= batch_size:
            _flush()
    _flush()
    return total


# ---------------------------------------------------------------------------
# Entry point
# ---------------------------------------------------------------------------


def run(
    conn,
    *,
    top_k: int,
    threshold: float,
    max_rows: int,
    dry_run: bool = False,
    db_url: str | None = None,
) -> int:
    """Core logic — factored out of main() so tests can drive it with a fake conn.

    Returns the number of edges upserted (0 when embedding table is empty).
    Raises RuntimeError when the safety cap is exceeded.
    """
    if top_k <= 0:
        raise ValueError(f"top_k must be positive, got {top_k}")
    if not (0.0 <= threshold <= 1.0):
        raise ValueError(f"threshold must be in [0, 1], got {threshold}")
    if max_rows <= 0:
        raise ValueError(f"max_rows must be positive, got {max_rows}")

    n_embeddings = count_embeddings(conn)
    if n_embeddings == 0:
        print(
            "[semantic-edges] technology_embedding is empty — no-op.\n"
            "  (This is expected on first run with PIPELINE_TRAIN=0;"
            " embeddings are produced by compute_embeddings.py in the"
            " train stage.)"
        )
        return 0

    expected_upper_bound = n_embeddings * top_k
    if expected_upper_bound > max_rows:
        raise RuntimeError(
            f"[semantic-edges] upper bound on semantic edges "
            f"(n_embeddings={n_embeddings} * top_k={top_k} = "
            f"{expected_upper_bound}) exceeds hard cap {max_rows}. "
            "Refusing to run — tighten SEMANTIC_EDGE_TOP_K or raise "
            "SEMANTIC_EDGE_MAX_ROWS explicitly if you know what you are doing."
        )

    filter_suppressed = has_suppressed_at_column(conn)
    if not filter_suppressed:
        # TODO(stream-A/V16): drop this branch once V16 adds
        # technology.suppressed_at.
        print(
            "[semantic-edges] technology.suppressed_at not present — "
            "skipping suppression filter (expected until Stream A's V16 lands)."
        )

    sql = build_select_sql(top_k, threshold, filter_suppressed)

    if dry_run:
        print(
            f"[semantic-edges] dry-run: would query {n_embeddings} embeddings "
            f"with K={top_k}, threshold={threshold}, "
            f"filter_suppressed={filter_suppressed}"
        )
        print(f"[semantic-edges] SQL:\n{sql}")
        return 0

    print(
        f"[semantic-edges] scanning {n_embeddings} embeddings "
        f"(K={top_k}, threshold={threshold}, "
        f"filter_suppressed={filter_suppressed})"
    )

    # Server-side cursor keeps memory bounded on the READ side. We must
    # not share a connection between the named read cursor and the write
    # path — the writer commits, which invalidates named cursors with
    #   psycopg2.ProgrammingError: named cursor isn't valid anymore
    # Open a separate write connection using the full DATABASE_URL
    # (passed in as db_url). psycopg2's conn.dsn DROPS the password, so
    # we can't reuse it for auth. In tests db_url is None and conn is
    # a fake — fall back to reusing it (mocks don't care about
    # named-cursor invalidation semantics).
    write_conn = None
    owns_write_conn = False
    if db_url:
        try:
            write_conn = psycopg2.connect(db_url)
            owns_write_conn = True
        except Exception as exc:  # noqa: BLE001
            print(f"[semantic-edges] secondary connection failed ({exc}); "
                  f"falling back to single-connection mode — larger runs "
                  f"may hit named-cursor invalidation")
            write_conn = conn
    else:
        write_conn = conn

    try:
        with conn.cursor(name="semantic_edges_cur") as cur:
            cur.itersize = 5000
            cur.execute(sql, (threshold,))

            def _row_iter():
                for from_id, to_id, similarity in cur:
                    # Defensive: enforce invariants at the Python layer too
                    # so the contract is resilient to any SQL rewrite mishap.
                    if from_id == to_id:
                        continue
                    if similarity is None or similarity < threshold:
                        continue
                    yield from_id, to_id, float(similarity)

            written = upsert_semantic_edges(write_conn, _row_iter())
    finally:
        if owns_write_conn and write_conn is not None:
            write_conn.close()

    print(
        f"[semantic-edges] upserted {written} semantically_related edges "
        f"into tech_adjacency"
    )
    return written


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Extract semantically_related edges from technology_embedding."
    )
    parser.add_argument("--db-url", default=DEFAULT_DB_URL)
    parser.add_argument(
        "--top-k",
        type=int,
        default=_env_int("SEMANTIC_EDGE_TOP_K", DEFAULT_TOP_K),
        help="Number of nearest neighbours per source entity (default 10)",
    )
    parser.add_argument(
        "--threshold",
        type=float,
        default=_env_float("SEMANTIC_EDGE_THRESHOLD", DEFAULT_THRESHOLD),
        help="Minimum cosine similarity to keep an edge (default 0.7)",
    )
    parser.add_argument(
        "--max-rows",
        type=int,
        default=_env_int("SEMANTIC_EDGE_MAX_ROWS", DEFAULT_MAX_ROWS),
        help="Hard cap on total upserted semantic edges (default 300000)",
    )
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args(argv)

    try:
        conn = psycopg2.connect(args.db_url)
    except Exception as exc:  # noqa: BLE001
        print(f"[semantic-edges] ERROR: cannot connect to {args.db_url}: {exc}",
              file=sys.stderr)
        return 1

    try:
        run(
            conn,
            top_k=args.top_k,
            threshold=args.threshold,
            max_rows=args.max_rows,
            dry_run=args.dry_run,
            db_url=args.db_url,
        )
        return 0
    except RuntimeError as exc:
        print(f"[semantic-edges] ERROR: {exc}", file=sys.stderr)
        return 2
    except Exception as exc:  # noqa: BLE001
        print(f"[semantic-edges] ERROR: {exc}", file=sys.stderr)
        import traceback
        traceback.print_exc()
        return 1
    finally:
        conn.close()


if __name__ == "__main__":
    sys.exit(main())

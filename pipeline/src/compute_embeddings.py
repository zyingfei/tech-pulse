#!/usr/bin/env python3
"""
Compute and store technology embeddings using sentence-transformers.

Reads technology name + description from PostgreSQL, generates 384-dim
embeddings using all-MiniLM-L6-v2, and upserts into technology_embedding.

The embeddings power:
  1. semantic_similarity feature (entity_feature table) — written here as
     cosine similarity to the category centroid
  2. ANN candidate retrieval (future) — via pgvector IVFFlat index

Idempotency:
  Checks embedding version in technology_embedding. If all entities already
  have the current version, skips unless --force is passed.

Usage:
  python compute_embeddings.py [--db-url URL] [--model MODEL] [--batch-size N]

Requires: pip install techpulse-pipeline[embeddings]
"""

from __future__ import annotations

import argparse
import os
import sys
from datetime import datetime, timezone
from pathlib import Path

import numpy as np
import psycopg2

DEFAULT_DB_URL = os.getenv("DATABASE_URL", "postgresql://techpulse:techpulse@localhost:5432/techpulse")
ROOT_DIR = Path(__file__).resolve().parents[2]

# Default model produces 384-dim vectors matching technology_embedding.vector(384)
DEFAULT_MODEL = "all-MiniLM-L6-v2"
EMBEDDING_DIM = 384


def load_technologies(conn) -> list[dict]:
    """Load technology id, name, description from the database."""
    with conn.cursor() as cur:
        cur.execute(
            "SELECT id, name, COALESCE(description, '') FROM technology ORDER BY id"
        )
        return [
            {"id": row[0], "name": row[1], "description": row[2]}
            for row in cur.fetchall()
        ]


def needs_update(conn, version: str, force: bool) -> bool:
    """Check if embeddings need to be recomputed."""
    if force:
        return True
    with conn.cursor() as cur:
        # Count technologies without embeddings or with outdated version
        cur.execute(
            """
            SELECT COUNT(*) FROM technology t
            LEFT JOIN technology_embedding te ON te.tech_id = t.id
            WHERE te.tech_id IS NULL OR te.version != %s
            """,
            (version,),
        )
        missing = cur.fetchone()[0]
    if missing == 0:
        print(f"[embed] all entities have version={version} embeddings — skipping")
        return False
    print(f"[embed] {missing} entities need embedding update")
    return True


def build_texts(technologies: list[dict]) -> list[str]:
    """Build embedding input texts from name + description.

    Format: "name: description" or just "name" if no description.
    Keeps it simple — sentence-transformers handles tokenization.
    """
    texts = []
    for t in technologies:
        desc = t["description"].strip()
        if desc:
            texts.append(f"{t['name']}: {desc}")
        else:
            texts.append(t["name"])
    return texts


def encode_embeddings(
    texts: list[str],
    model_name: str = DEFAULT_MODEL,
    batch_size: int = 64,
) -> np.ndarray:
    """Encode texts into embeddings using sentence-transformers.

    Returns array of shape (len(texts), EMBEDDING_DIM).
    """
    from sentence_transformers import SentenceTransformer

    print(f"[embed] loading model: {model_name}")
    model = SentenceTransformer(model_name)

    print(f"[embed] encoding {len(texts)} texts (batch_size={batch_size})")
    embeddings = model.encode(
        texts,
        batch_size=batch_size,
        show_progress_bar=True,
        normalize_embeddings=True,  # L2 normalize for cosine similarity
    )

    assert embeddings.shape[1] == EMBEDDING_DIM, (
        f"Expected {EMBEDDING_DIM}-dim embeddings, got {embeddings.shape[1]}"
    )

    return embeddings


def store_embeddings(
    conn,
    technologies: list[dict],
    embeddings: np.ndarray,
    version: str,
) -> None:
    """Upsert embeddings into technology_embedding table."""
    now = datetime.now(timezone.utc)

    with conn.cursor() as cur:
        # Batch upsert using executemany with pgvector's vector format
        for i, tech in enumerate(technologies):
            vec = embeddings[i].tolist()
            vec_str = "[" + ",".join(f"{v:.8f}" for v in vec) + "]"
            cur.execute(
                """
                INSERT INTO technology_embedding (tech_id, embedding, version, updated_at)
                VALUES (%s, %s::vector, %s, %s)
                ON CONFLICT (tech_id) DO UPDATE
                    SET embedding = EXCLUDED.embedding,
                        version = EXCLUDED.version,
                        updated_at = EXCLUDED.updated_at
                """,
                (tech["id"], vec_str, version, now),
            )
            if (i + 1) % 500 == 0:
                conn.commit()
                print(f"[embed] upserted {i + 1}/{len(technologies)} embeddings")

    conn.commit()
    print(f"[embed] stored {len(technologies)} embeddings (version={version})")


def compute_semantic_features(
    conn,
    technologies: list[dict],
    embeddings: np.ndarray,
    snapshot_ver: str | None,
) -> None:
    """Compute semantic_similarity as cosine similarity to category centroid.

    For each entity, semantic_similarity = average cosine similarity to its
    K nearest neighbors. This captures how "mainstream" vs "niche" a technology
    is in the embedding space.

    Written to entity_feature if snapshot_ver is provided.
    """
    if not snapshot_ver:
        print("[embed] no snapshot_ver — skipping semantic_similarity feature writes")
        return

    # Compute pairwise cosine similarity (embeddings are already L2-normalized)
    # For each entity, average similarity to top-10 nearest neighbors
    K = 10
    n = len(technologies)

    print(f"[embed] computing semantic_similarity (top-{K} neighbor avg) for {n} entities")

    # Batch matrix multiply for efficiency
    sim_scores = {}
    batch_size = 500
    for start in range(0, n, batch_size):
        end = min(start + batch_size, n)
        batch_emb = embeddings[start:end]  # (batch, 384)
        # Cosine similarity against all embeddings (already normalized → dot product)
        sims = batch_emb @ embeddings.T  # (batch, n)

        for i in range(end - start):
            global_idx = start + i
            # Exclude self-similarity
            row = sims[i].copy()
            row[global_idx] = -1.0
            # Average of top-K similarities
            top_k_sims = np.partition(row, -K)[-K:]
            avg_sim = float(np.mean(top_k_sims))
            # Clamp to [0, 1]
            sim_scores[technologies[global_idx]["id"]] = max(0.0, min(1.0, avg_sim))

    # Normalize to [0, 1] range
    if sim_scores:
        max_sim = max(sim_scores.values())
        min_sim = min(sim_scores.values())
        sim_range = max_sim - min_sim
        if sim_range > 1e-6:
            sim_scores = {
                k: (v - min_sim) / sim_range for k, v in sim_scores.items()
            }

    # Write to entity_feature
    with conn.cursor() as cur:
        # Check feature_set_version
        cur.execute(
            "SELECT feature_set_version FROM active_feature_set WHERE id = 'default'"
        )
        row = cur.fetchone()
        if not row:
            print("[embed] WARNING: no active_feature_set — skipping feature writes")
            return
        feature_set_version = row[0]

        count = 0
        for tech_id, score in sim_scores.items():
            cur.execute(
                """
                INSERT INTO entity_feature
                    (tech_id, snapshot_ver, feature_set_version, feature_name,
                     source_key, value, confidence)
                VALUES (%s, %s, %s, 'semantic_similarity', 'graph', %s, %s)
                ON CONFLICT (tech_id, snapshot_ver, feature_set_version, feature_name, source_key)
                DO UPDATE SET value = EXCLUDED.value, confidence = EXCLUDED.confidence
                """,
                (tech_id, snapshot_ver, feature_set_version, score, 1.0),
            )
            count += 1
            if count % 500 == 0:
                conn.commit()

    conn.commit()
    print(f"[embed] wrote semantic_similarity for {count} entities (snapshot={snapshot_ver})")


def save_embeddings_parquet(
    technologies: list[dict],
    embeddings: np.ndarray,
    output_path: Path,
) -> None:
    """Save embeddings as a parquet file for offline analysis."""
    import polars as pl

    df = pl.DataFrame({
        "tech_id": [t["id"] for t in technologies],
        "name": [t["name"] for t in technologies],
        "embedding": embeddings.tolist(),
    })
    output_path.parent.mkdir(parents=True, exist_ok=True)
    df.write_parquet(output_path)
    print(f"[embed] saved embeddings parquet: {output_path}")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Compute technology embeddings")
    parser.add_argument("--db-url", default=DEFAULT_DB_URL)
    parser.add_argument("--model", default=DEFAULT_MODEL, help="sentence-transformers model name")
    parser.add_argument("--batch-size", type=int, default=64)
    parser.add_argument("--force", action="store_true", help="Recompute even if version matches")
    parser.add_argument(
        "--snapshot-ver", default=None,
        help="Write semantic_similarity to entity_feature for this snapshot",
    )
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args(argv)

    # Version is model name — changes when model changes
    version = args.model

    conn = psycopg2.connect(args.db_url)
    try:
        technologies = load_technologies(conn)
        if not technologies:
            print("[embed] no technologies found in database")
            return 1
        print(f"[embed] loaded {len(technologies)} technologies")

        if not args.force and not needs_update(conn, version, args.force):
            # Even if embeddings are current, still compute features if snapshot_ver given
            if args.snapshot_ver:
                with conn.cursor() as cur:
                    cur.execute(
                        "SELECT tech_id, embedding FROM technology_embedding WHERE version = %s",
                        (version,),
                    )
                    rows = cur.fetchall()
                if rows:
                    tech_map = {t["id"]: t for t in technologies}
                    ordered_techs = [tech_map[r[0]] for r in rows if r[0] in tech_map]
                    emb_array = np.array([r[1] for r in rows if r[0] in tech_map], dtype=np.float32)
                    compute_semantic_features(conn, ordered_techs, emb_array, args.snapshot_ver)
            return 0

        if args.dry_run:
            print(f"[embed] dry-run: would encode {len(technologies)} texts with {args.model}")
            return 0

        texts = build_texts(technologies)
        embeddings = encode_embeddings(texts, args.model, args.batch_size)

        store_embeddings(conn, technologies, embeddings, version)

        # Save parquet artifact
        parquet_path = ROOT_DIR / "data" / "features" / "technology_embeddings.parquet"
        save_embeddings_parquet(technologies, embeddings, parquet_path)

        # Compute semantic_similarity feature
        compute_semantic_features(conn, technologies, embeddings, args.snapshot_ver)

        return 0

    except Exception as exc:
        print(f"[embed] ERROR: {exc}", file=sys.stderr)
        import traceback
        traceback.print_exc()
        return 1
    finally:
        conn.close()


if __name__ == "__main__":
    sys.exit(main())

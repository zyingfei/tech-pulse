#!/usr/bin/env python3
"""Compute per-tech weekly mention signals from HN and GH Archive data.

Reads:
  - data/discussion_signals.parquet  (HN posts: id, title, score, timestamp, date)
  - data/gh_archive_events.parquet   (GH events: repo_name, type, timestamp)
  - data/entity_snapshot.parquet     (resolved entities: entity_id, display_name, aliases)

Writes to Postgres trend_metric table:
  (tech_id, metric_type, value, timestamp)
  metric_type: 'hn_mentions' | 'gh_events'

This is idempotent — uses ON CONFLICT DO UPDATE.

Matching strategy — 100% Polars/Rust, zero Python iteration over titles:
  1. Single-word entities  → tokenize → hash join (O(words))
  2. Phrase entities       → str.extract_all regex (small pattern set)
  DataFrames flow directly to the DB upsert; no Python dict intermediaries.
"""

import os
import re
import sys
from pathlib import Path

import polars as pl
import psycopg2
from psycopg2.extras import execute_values

ROOT_DIR = Path(__file__).resolve().parents[2]
DATA_DIR = ROOT_DIR / "data"

MIN_NAME_LENGTH = 3

# Minimum number of distinct data sources an entity must appear in before its
# names are included in the mention-signal lookup.  Kept in sync with
# extract_comention_edges.py.  See that file for the rationale.
MIN_SOURCE_COUNT = 2

CASE_SENSITIVE_NAMES = {
    "go", "rust", "swift", "dart", "ruby", "julia", "scala",
    "spring", "flask", "express", "next", "vue", "react",
    "kafka", "redis", "docker", "ansible", "terraform",
    "helm", "nginx", "git",
}

_WORD_RE = re.compile(r"^\w+$")


def _name_variants(name: str) -> set[str]:
    """Punctuation-tolerant variants so "Argo CD" / "argo-cd" / "argocd" unify.

    Mirrors extract_comention_edges._name_variants to keep the mention-signal
    lookup consistent with edge extraction.
    """
    if not name:
        return set()
    lower = name.strip().lower()
    out = {lower}
    if "-" in lower:
        out.add(lower.replace("-", " "))
    if "_" in lower:
        out.add(lower.replace("_", " "))
    stripped_spaces = "".join(lower.split())
    if stripped_spaces != lower:
        out.add(stripped_spaces)
    no_punct = "".join(c for c in lower if c.isalnum() or c == " ")
    if no_punct != lower:
        out.add(no_punct)
    no_space_no_punct = "".join(c for c in lower if c.isalnum())
    if no_space_no_punct:
        out.add(no_space_no_punct)
    return {v for v in out if v}


def _build_lookup(snapshot_path: Path):
    """Partition entity names into three lookup structures.

    Returns:
        ci_word_df:    DataFrame(token_lower, entity_id)
        cs_word_df:    DataFrame(token, entity_id)
        phrase_pat:    str | None
        phrase_eid_df: DataFrame(name_lower, entity_id)

    Curated entries AND entities with hand-seeded IDs (SEEDED_ENTITY_IDS in
    resolve_entities) bypass the MIN_SOURCE_COUNT gate — they are known-real
    essentials that the public UI will probably display and therefore need
    time-series data even if they only appear in one ingestion source.
    """
    from resolve_entities import SEEDED_ENTITY_IDS
    seeded_entity_ids = set(SEEDED_ENTITY_IDS.values())

    df = pl.read_parquet(snapshot_path)
    name_to_eid: dict[str, str] = {}
    for row in df.iter_rows(named=True):
        sources = row.get("sources") or []
        is_curated = "curated" in sources
        is_seeded = row.get("entity_id") in seeded_entity_ids
        if (
            not is_curated
            and not is_seeded
            and (row.get("source_count") or 0) < MIN_SOURCE_COUNT
        ):
            continue
        eid = row["entity_id"]
        bases: list[str] = []
        for name in (row.get("display_name", ""), row.get("canonical_name", "")):
            if name:
                bases.append(name)
        for alias in (row.get("aliases") or []):
            if alias:
                bases.append(alias)
        for base in bases:
            for variant in _name_variants(base):
                if len(variant) >= MIN_NAME_LENGTH:
                    name_to_eid.setdefault(variant, eid)

    cs_words: dict[str, str] = {}
    ci_words: dict[str, str] = {}
    phrases: dict[str, str] = {}

    for name, eid in name_to_eid.items():
        if _WORD_RE.match(name):
            (cs_words if name in CASE_SENSITIVE_NAMES else ci_words)[name] = eid
        else:
            phrases[name] = eid

    cs_word_df = pl.DataFrame({"token": list(cs_words.keys()), "entity_id": list(cs_words.values())})
    ci_word_df = pl.DataFrame({"token_lower": list(ci_words.keys()), "entity_id": list(ci_words.values())})

    phrase_names = sorted(phrases, key=len, reverse=True)
    phrase_pat = (
        r"(?i)\b(" + "|".join(re.escape(n) for n in phrase_names) + r")\b"
        if phrase_names else None
    )
    phrase_eid_df = pl.DataFrame({"name_lower": list(phrases.keys()), "entity_id": list(phrases.values())})

    print(
        f"[signals] {len(name_to_eid)} names: "
        f"{len(cs_words)} CS-word + {len(ci_words)} CI-word + {len(phrases)} phrases"
    )
    return ci_word_df, cs_word_df, phrase_pat, phrase_eid_df


def _count_signals(
    df: pl.DataFrame,
    text_col: str,
    ci_word_df: pl.DataFrame,
    cs_word_df: pl.DataFrame,
    phrase_pat: str | None,
    phrase_eid_df: pl.DataFrame,
) -> pl.DataFrame:
    """Hybrid: hash-join for single-word entities, regex for phrases.

    Returns DataFrame(entity_id, week, count).
    """
    ts_col = pl.col("timestamp")
    if df.schema["timestamp"] in (pl.Int64, pl.Int32, pl.UInt32, pl.UInt64):
        ts_col = pl.from_epoch(ts_col, time_unit="s")
    df = df.with_columns(ts_col.dt.truncate("1w").alias("week"))
    # Normalize week to tz-naive: different source parquets (HN vs GH) may produce
    # Datetime('μs') vs Datetime('μs', 'UTC'), causing pl.concat to fail.
    week_dtype = df.schema["week"]
    if isinstance(week_dtype, pl.Datetime) and week_dtype.time_zone is not None:
        df = df.with_columns(pl.col("week").dt.replace_time_zone(None))

    frames = []

    # 1. CI single-word: lowercase text → tokenize → hash join
    if len(ci_word_df) > 0:
        frames.append(
            df.select([
                pl.col("week"),
                pl.col(text_col).fill_null("").str.to_lowercase()
                  .str.extract_all(r"\w+").alias("tokens"),
            ])
            .explode("tokens")
            .filter(pl.col("tokens").is_not_null())
            .join(ci_word_df, left_on="tokens", right_on="token_lower", how="inner")
            .group_by(["entity_id", "week"])
            .agg(pl.len().alias("count"))
        )

    # 2. CS single-word: original-case tokenize → exact join
    if len(cs_word_df) > 0:
        frames.append(
            df.select([
                pl.col("week"),
                pl.col(text_col).fill_null("").str.extract_all(r"\w+").alias("tokens"),
            ])
            .explode("tokens")
            .filter(pl.col("tokens").is_not_null())
            .join(cs_word_df, left_on="tokens", right_on="token", how="inner")
            .group_by(["entity_id", "week"])
            .agg(pl.len().alias("count"))
        )

    # 3. CI phrases: batched regex extract_all.
    # The Rust regex engine has a 10 MB compiled DFA limit; a large alternation
    # can exceed it. Chunk the phrase list into PHRASE_BATCH-sized pieces so
    # each individual regex compiles cleanly, then union the results.
    _PHRASE_BATCH = 1500
    if len(phrase_eid_df) > 0:
        phrase_names = phrase_eid_df["name_lower"].to_list()
        for i in range(0, len(phrase_names), _PHRASE_BATCH):
            batch = phrase_names[i : i + _PHRASE_BATCH]
            batch_pat = (
                r"(?i)\b("
                + "|".join(re.escape(n) for n in sorted(batch, key=len, reverse=True))
                + r")\b"
            )
            batch_eid = phrase_eid_df.filter(pl.col("name_lower").is_in(batch))
            frames.append(
                df.select([
                    pl.col("week"),
                    pl.col(text_col).fill_null("").str.extract_all(batch_pat).alias("matches"),
                ])
                .explode("matches")
                .filter(pl.col("matches").is_not_null())
                .with_columns(pl.col("matches").str.to_lowercase().alias("name_lower"))
                .join(batch_eid, on="name_lower", how="inner")
                .group_by(["entity_id", "week"])
                .agg(pl.len().alias("count"))
            )

    if not frames:
        return pl.DataFrame({"entity_id": pl.Series([], dtype=pl.Utf8), "week": pl.Series([], dtype=pl.Date), "count": pl.Series([], dtype=pl.UInt32)})

    result = frames[0]
    for other in frames[1:]:
        result = (
            pl.concat([result, other])
            .group_by(["entity_id", "week"])
            .agg(pl.col("count").sum())
        )
    return result


def compute_hn_signals(
    discussion_path: Path,
    ci_word_df: pl.DataFrame,
    cs_word_df: pl.DataFrame,
    phrase_pat: str | None,
    phrase_eid_df: pl.DataFrame,
) -> pl.DataFrame:
    """Returns DataFrame(entity_id, week, count) or empty DataFrame."""
    _empty = pl.DataFrame({"entity_id": pl.Series([], dtype=pl.Utf8), "week": pl.Series([], dtype=pl.Date), "count": pl.Series([], dtype=pl.UInt32)})

    if not discussion_path.exists():
        print("[signals] discussion_signals.parquet not found — skipping HN signals")
        return _empty

    df = pl.read_parquet(discussion_path)
    if "title" not in df.columns or "timestamp" not in df.columns:
        print("[signals] unexpected schema in discussion_signals.parquet — skipping")
        return _empty

    result = _count_signals(df, "title", ci_word_df, cs_word_df, phrase_pat, phrase_eid_df)
    print(f"[signals] HN: {len(result)} (entity, week) mention pairs from {len(df)} posts")
    return result


def compute_gh_signals(
    gh_archive_path: Path,
    ci_word_df: pl.DataFrame,
    cs_word_df: pl.DataFrame,
    phrase_pat: str | None,
    phrase_eid_df: pl.DataFrame,
) -> pl.DataFrame:
    """Returns DataFrame(entity_id, week, count) or empty DataFrame."""
    _empty = pl.DataFrame({"entity_id": pl.Series([], dtype=pl.Utf8), "week": pl.Series([], dtype=pl.Date), "count": pl.Series([], dtype=pl.UInt32)})

    if not gh_archive_path.exists():
        print("[signals] gh_archive_events.parquet not found — skipping GH signals")
        return _empty

    df = pl.read_parquet(gh_archive_path)
    if "repo_name" not in df.columns or "timestamp" not in df.columns:
        print("[signals] unexpected schema in gh_archive_events.parquet — skipping")
        return _empty

    df = df.with_columns(
        pl.col("repo_name").str.split("/").list.last().alias("repo_name")
    )

    result = _count_signals(df, "repo_name", ci_word_df, cs_word_df, phrase_pat, phrase_eid_df)
    print(f"[signals] GH Archive: {len(result)} (entity, week) event pairs from {len(df)} events")
    return result


def upsert_trend_metrics(
    conn,
    hn_result: pl.DataFrame,
    gh_result: pl.DataFrame,
) -> int:
    """Combine HN and GH DataFrames and upsert in one batch.

    DataFrames flow directly here — no Python dict intermediary.
    The only Python iteration is .rows() at the psycopg2 boundary.
    """
    combined = pl.concat([
        hn_result.with_columns(pl.lit("hn_mentions").alias("metric_type")),
        gh_result.with_columns(pl.lit("gh_events").alias("metric_type")),
    ]).select(["entity_id", "metric_type", "count", "week"])

    if len(combined) == 0:
        print("[signals] no trend metric rows to upsert")
        return 0

    # Filter to tech_ids that actually exist in the technology table.
    # load_postgres dedups entity_snapshot by LOWER(name) and drops some ids;
    # trend_metric.tech_id has a FK so we'd fail on those.
    with conn.cursor() as cur:
        cur.execute("SELECT id FROM technology")
        live_ids = {row[0] for row in cur.fetchall()}

    before = len(combined)
    combined = combined.filter(pl.col("entity_id").is_in(live_ids))
    dropped = before - len(combined)
    if dropped:
        print(
            f"[signals] dropped {dropped} rows referencing "
            f"tech_ids not in technology (deduped by load_postgres)"
        )

    if len(combined) == 0:
        print("[signals] all rows filtered out — no trend metric to upsert")
        return 0

    # Single conversion at the DB boundary — unavoidable for psycopg2
    rows = combined.rows()

    with conn.cursor() as cur:
        execute_values(
            cur,
            """
            INSERT INTO trend_metric (tech_id, metric_type, value, timestamp)
            VALUES %s
            ON CONFLICT (tech_id, metric_type, timestamp)
            DO UPDATE SET value = EXCLUDED.value
            """,
            rows,
        )
    conn.commit()
    print(f"[signals] upserted {len(rows)} rows into trend_metric")
    return len(rows)


def main() -> int:
    db_url = os.getenv("DATABASE_URL", "postgresql://techpulse:techpulse@localhost:5432/techpulse")

    snapshot_path = DATA_DIR / "entity_snapshot.parquet"
    discussion_path = DATA_DIR / "discussion_signals.parquet"
    gh_archive_path = DATA_DIR / "gh_archive_events.parquet"

    if not snapshot_path.exists():
        print(f"[signals] ERROR: entity_snapshot.parquet not found at {snapshot_path}", file=sys.stderr)
        return 1

    print("[signals] building entity lookup...")
    ci_word_df, cs_word_df, phrase_pat, phrase_eid_df = _build_lookup(snapshot_path)

    hn_result = compute_hn_signals(discussion_path, ci_word_df, cs_word_df, phrase_pat, phrase_eid_df)
    gh_result = compute_gh_signals(gh_archive_path, ci_word_df, cs_word_df, phrase_pat, phrase_eid_df)

    if len(hn_result) == 0 and len(gh_result) == 0:
        print("[signals] no signals computed — trend_metric will remain empty")
        return 0

    try:
        conn = psycopg2.connect(db_url)
        total = upsert_trend_metrics(conn, hn_result, gh_result)
        conn.close()
        print(f"[signals] done. {total} trend_metric rows written.")
    except Exception as e:
        print(f"[signals] ERROR: {e}", file=sys.stderr)
        return 1

    return 0


if __name__ == "__main__":
    sys.exit(main())

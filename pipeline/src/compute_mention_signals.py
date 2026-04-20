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

# Common English words that should never be treated as tech entity names.
# Kept in sync with extract_comention_edges.py.
STOPWORDS: frozenset[str] = frozenset({
    "a", "an", "the", "and", "or", "not", "but", "nor", "so", "yet",
    "in", "on", "at", "to", "for", "of", "by", "as", "is", "it",
    "be", "do", "go", "if", "me", "my", "no", "up", "us", "we",
    "all", "and", "any", "are", "but", "can", "did", "few", "for",
    "get", "got", "had", "has", "her", "him", "his", "how", "its",
    "let", "may", "new", "now", "old", "one", "our", "out", "own",
    "put", "run", "see", "set", "she", "the", "too", "two", "use",
    "was", "way", "who", "why", "yes", "yet", "you",
    "also", "back", "been", "call", "came", "come", "each", "even",
    "from", "give", "have", "here", "just", "know", "last", "like",
    "long", "look", "made", "make", "more", "most", "move", "much",
    "need", "next", "only", "open", "over", "part", "same", "seem",
    "some", "such", "take", "than", "that", "them", "then", "they",
    "this", "time", "turn", "used", "very", "well", "when", "will",
    "with", "your",
    # Generic technical jargon that are too broad as entity names
    "core", "base", "data", "emit", "hook", "init", "main", "node",
    "port", "read", "repo", "root", "send", "show", "size", "sort",
    "sync", "test", "type", "util", "view", "work", "write",
    "cluster", "server", "client", "source", "target", "worker",
    "module", "plugin", "helper", "parser", "loader", "logger",
    "config", "option", "output", "format", "result", "status",
    "create", "delete", "update", "insert", "select", "filter",
    "package", "project", "release", "version", "manager",
    "handler", "builder", "service", "context", "request", "response",
})

_WORD_RE = re.compile(r"^\w+$")


def _build_lookup(snapshot_path: Path):
    """Partition entity names into three lookup structures.

    Returns:
        ci_word_df:    DataFrame(token_lower, entity_id)
        cs_word_df:    DataFrame(token, entity_id)
        phrase_pat:    str | None
        phrase_eid_df: DataFrame(name_lower, entity_id)
    """
    df = pl.read_parquet(snapshot_path)
    name_to_eid: dict[str, str] = {}
    for row in df.iter_rows(named=True):
        if (row.get("source_count") or 0) < MIN_SOURCE_COUNT:
            continue
        eid = row["entity_id"]
        for name in [row.get("display_name", ""), row.get("canonical_name", "")]:
            if name and len(name) >= MIN_NAME_LENGTH:
                name_to_eid.setdefault(name.lower(), eid)
        for alias in (row.get("aliases") or []):
            if alias and len(alias) >= MIN_NAME_LENGTH:
                name_to_eid.setdefault(alias.lower(), eid)

    cs_words: dict[str, str] = {}
    ci_words: dict[str, str] = {}
    phrases: dict[str, str] = {}

    for name, eid in name_to_eid.items():
        if _WORD_RE.match(name):
            if name in STOPWORDS:
                continue  # drop generic English words / jargon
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

#!/usr/bin/env python3
"""Compute per-tech mention signals from HN and GH Archive data.

Reads:
  - data/discussion_signals.parquet      (HN posts from HF dataset: historical)
  - data/discussion_signals_live.parquet (HN posts from Algolia/Firebase: last 30d)
  - data/gh_archive_events.parquet       (GH events: repo_name, type, timestamp)
  - data/entity_snapshot.parquet         (resolved entities: entity_id, display_name, aliases)

The two HN parquet trees are UNIONed via ``_io_utils.load_parquet_any_union``
before matching so weekly mention counts include both historical and live
posts — the live directory is optional; if absent the pipeline degrades to
historical-only without error.

Writes two routed outputs (see docs/architecture/signal_sources.md):
  - trend_metric             (tech_id, metric_type='hn_mentions', value, timestamp)
                             HN is a dense time-series with many weekly buckets.
  - entity_snapshot_signal   (tech_id, source='gh_archive',
                              signal_type='gh_hourly_activity', value, observed_at)
                             GH Archive ingest fetches a SINGLE HOUR of events;
                             it is a point-in-time snapshot, not a trend.
                             Mixing it into trend_metric previously corrupted
                             the label-window anchor (see V15 migration note).

Both paths are idempotent — uses ON CONFLICT DO UPDATE.

Matching strategy — 100% Polars/Rust, zero Python iteration over titles:
  1. Single-word entities  → tokenize → hash join (O(words))
  2. Phrase entities       → str.extract_all regex (small pattern set)
  DataFrames flow directly to the DB upsert; no Python dict intermediaries.
"""

import os
import re
import sys
from datetime import datetime, timezone
from pathlib import Path

import polars as pl
import psycopg2
from psycopg2.extras import execute_values

from _coverage import write_coverage
from _io_utils import EmptyParquetError, load_parquet_any, load_parquet_any_union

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
    discussion_live_path: Path | None = None,
) -> pl.DataFrame:
    """Returns DataFrame(entity_id, week, count) or empty DataFrame.

    ``discussion_live_path`` optionally points at the sibling
    ``discussion_signals_live.parquet/`` directory produced by
    ``ingest_hn_live.py``.  When present and non-empty it is UNIONed
    with the historical HN parquet before counting, so live posts
    fed by Algolia/Firebase surface in weekly mention signals without
    needing a second pass through the matcher.  Absent/empty live
    path degrades gracefully to historical-only behaviour.
    """
    _empty = pl.DataFrame({"entity_id": pl.Series([], dtype=pl.Utf8), "week": pl.Series([], dtype=pl.Date), "count": pl.Series([], dtype=pl.UInt32)})

    # Collect whichever HN parquet sources actually exist on disk.  If
    # both live + historical are present we union; if just one, we read
    # that one only.  If neither, we skip HN signals entirely.
    source_paths: list[Path] = []
    if discussion_path and discussion_path.exists():
        source_paths.append(discussion_path)
    if discussion_live_path and discussion_live_path.exists():
        source_paths.append(discussion_live_path)

    if not source_paths:
        print("[signals] no HN discussion parquet found — skipping HN signals")
        return _empty

    try:
        if len(source_paths) == 1:
            df = load_parquet_any(source_paths[0])
        else:
            # Dedup on HN item id — historical and live trees can both include
            # the same post if their time windows overlap (today they don't,
            # but the HF dataset may be refreshed with a later cutoff in the
            # future, or Algolia's window may be extended). Without dedup the
            # post would contribute twice to (entity, week) counts.
            df = load_parquet_any_union(source_paths, dedup_on="id")
    except EmptyParquetError as e:
        # Ingest dir exists but holds no part-*.parquet — e.g. a prior run
        # flushed zero rows, or PIPELINE_SKIP_HN=1 left the dir untouched.
        print(f"[signals] HN discussion parquet is empty — skipping: {e}")
        return _empty
    if "title" not in df.columns or "timestamp" not in df.columns:
        print("[signals] unexpected schema in discussion_signals.parquet — skipping")
        return _empty

    result = _count_signals(df, "title", ci_word_df, cs_word_df, phrase_pat, phrase_eid_df)
    print(
        f"[signals] HN: {len(result)} (entity, week) mention pairs from "
        f"{len(df)} posts across {len(source_paths)} source(s)"
    )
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


def _live_tech_ids(conn) -> set[str]:
    """Read the live id set from the technology table.

    Both trend_metric.tech_id and entity_snapshot_signal.tech_id have FKs to
    technology; load_postgres dedups entity_snapshot by LOWER(name) and drops
    some ids, so we filter before upsert to avoid FK violations.
    """
    with conn.cursor() as cur:
        cur.execute("SELECT id FROM technology")
        return {row[0] for row in cur.fetchall()}


def upsert_trend_metrics(conn, hn_result: pl.DataFrame) -> int:
    """Upsert HN weekly mention counts into trend_metric.

    Only HN is a real weekly time-series. GH Archive — which today fetches a
    single hour — is a point-in-time snapshot and is routed to
    entity_snapshot_signal via upsert_snapshot_signals(). See
    docs/architecture/signal_sources.md.
    """
    hn_rows = hn_result.with_columns(
        pl.lit("hn_mentions").alias("metric_type")
    ).select(["entity_id", "metric_type", "count", "week"])

    if len(hn_rows) == 0:
        print("[signals] no HN trend_metric rows to upsert")
        return 0

    live_ids = _live_tech_ids(conn)

    before = len(hn_rows)
    hn_rows = hn_rows.filter(pl.col("entity_id").is_in(live_ids))
    dropped = before - len(hn_rows)
    if dropped:
        print(
            f"[signals] dropped {dropped} HN rows referencing "
            f"tech_ids not in technology (deduped by load_postgres)"
        )

    if len(hn_rows) == 0:
        print("[signals] all HN rows filtered out — no trend_metric to upsert")
        return 0

    # Single conversion at the DB boundary — unavoidable for psycopg2
    rows = hn_rows.rows()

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


def upsert_snapshot_signals(
    conn,
    gh_result: pl.DataFrame,
    observed_at: datetime,
    source_run_id: str | None,
) -> int:
    """Upsert GH Archive hourly activity counts into entity_snapshot_signal.

    GH Archive's current ingest URL references a single hour (e.g.
    2025-04-17-12.json.gz). That is a snapshot — not a weekly trend — so it
    is stored separately from trend_metric. observed_at reflects the hour the
    source records; available_at falls through to the DB DEFAULT now() to
    stamp when we could have known about it.

    source_run_id is the pipeline run identifier (from PIPELINE_RUN_ID env)
    so downstream analysis can scope or de-duplicate by run.
    """
    if len(gh_result) == 0:
        print("[signals] no GH snapshot rows to upsert")
        return 0

    gh_rows = gh_result.with_columns([
        pl.lit("gh_archive").alias("source"),
        pl.lit("gh_hourly_activity").alias("signal_type"),
        pl.lit(observed_at).alias("observed_at"),
        pl.lit(source_run_id).alias("source_run_id"),
    ]).select([
        "entity_id",
        "source",
        "signal_type",
        "count",
        "observed_at",
        "source_run_id",
    ])

    live_ids = _live_tech_ids(conn)

    before = len(gh_rows)
    gh_rows = gh_rows.filter(pl.col("entity_id").is_in(live_ids))
    dropped = before - len(gh_rows)
    if dropped:
        print(
            f"[signals] dropped {dropped} GH snapshot rows referencing "
            f"tech_ids not in technology (deduped by load_postgres)"
        )

    if len(gh_rows) == 0:
        print("[signals] all GH rows filtered out — no snapshot to upsert")
        return 0

    # Single conversion at the DB boundary — unavoidable for psycopg2
    rows = gh_rows.rows()

    with conn.cursor() as cur:
        execute_values(
            cur,
            """
            INSERT INTO entity_snapshot_signal
                (tech_id, source, signal_type, value, observed_at, source_run_id)
            VALUES %s
            ON CONFLICT (tech_id, source, signal_type, observed_at)
            DO UPDATE SET value = EXCLUDED.value
            """,
            rows,
        )
    conn.commit()
    print(f"[signals] upserted {len(rows)} rows into entity_snapshot_signal")
    return len(rows)


_GH_ARCHIVE_URL_RE = re.compile(r"(\d{4}-\d{2}-\d{2})-(\d{2})\.json\.gz")


def _parse_gh_archive_observed_at(url: str | None) -> datetime:
    """Parse the hour encoded in a GH Archive URL, e.g.
    `https://data.gharchive.org/2025-04-17-12.json.gz` → 2025-04-17 12:00 UTC.

    Falls back to datetime.now(timezone.utc) (with a warning) when the URL is
    missing or doesn't match the expected filename pattern.
    """
    if url:
        m = _GH_ARCHIVE_URL_RE.search(url)
        if m:
            date_part, hour_part = m.group(1), m.group(2)
            try:
                return datetime.strptime(
                    f"{date_part} {hour_part}", "%Y-%m-%d %H"
                ).replace(tzinfo=timezone.utc)
            except ValueError:
                pass
    print(
        f"[signals] WARNING: GH_ARCHIVE_URL {url!r} did not match "
        "'YYYY-MM-DD-HH.json.gz'; falling back to now() for observed_at",
        file=sys.stderr,
    )
    return datetime.now(timezone.utc)


def main() -> int:
    db_url = os.getenv("DATABASE_URL", "postgresql://techpulse:techpulse@localhost:5432/techpulse")

    snapshot_path = DATA_DIR / "entity_snapshot.parquet"
    discussion_path = DATA_DIR / "discussion_signals.parquet"
    discussion_live_path = DATA_DIR / "discussion_signals_live.parquet"
    gh_archive_path = DATA_DIR / "gh_archive_events.parquet"

    if not snapshot_path.exists():
        print(f"[signals] ERROR: entity_snapshot.parquet not found at {snapshot_path}", file=sys.stderr)
        return 1

    print("[signals] building entity lookup...")
    ci_word_df, cs_word_df, phrase_pat, phrase_eid_df = _build_lookup(snapshot_path)

    hn_result = compute_hn_signals(
        discussion_path,
        ci_word_df,
        cs_word_df,
        phrase_pat,
        phrase_eid_df,
        discussion_live_path=discussion_live_path,
    )
    gh_result = compute_gh_signals(gh_archive_path, ci_word_df, cs_word_df, phrase_pat, phrase_eid_df)

    observed_at = _parse_gh_archive_observed_at(os.getenv("GH_ARCHIVE_URL"))
    source_run_id = os.getenv("PIPELINE_RUN_ID") or None

    hn_total = 0
    gh_total = 0
    if len(hn_result) == 0 and len(gh_result) == 0:
        # Fall through so we still emit zero-row coverage records — the
        # CoverageGate needs to see them to detect silent regressions.
        print("[signals] no signals computed — trend_metric will remain empty")
    else:
        try:
            conn = psycopg2.connect(db_url)
            hn_total = upsert_trend_metrics(conn, hn_result)
            gh_total = upsert_snapshot_signals(conn, gh_result, observed_at, source_run_id)
            conn.close()
            print(
                f"[signals] done. {hn_total} trend_metric rows + "
                f"{gh_total} entity_snapshot_signal rows written."
            )
        except Exception as e:
            print(f"[signals] ERROR: {e}", file=sys.stderr)
            return 1

    # Additive: per-source coverage JSON — distinct from the raw-ingest
    # `hn` / `gh_archive` names so the summary disambiguates ingest-stage
    # coverage from mention-stage coverage.  Wrapped in try/except because
    # coverage is observability, not part of the signals contract.
    run_id = os.getenv("PIPELINE_RUN_ID")
    try:
        if len(hn_result) > 0:
            hn_entities = hn_result.select("entity_id").unique().height
            hn_week_min = hn_result["week"].min()
            hn_week_max = hn_result["week"].max()
            hn_min_dt = _to_utc(hn_week_min)
            hn_max_dt = _to_utc(hn_week_max)
        else:
            hn_entities = 0
            hn_min_dt = None
            hn_max_dt = None
        write_coverage(
            source="hn_mentions",
            run_id=run_id,
            rows_ingested=hn_total,
            entities_covered=hn_entities,
            observed_at_min=hn_min_dt,
            observed_at_max=hn_max_dt,
        )
    except Exception as e:
        print(f"[signals] WARNING: hn_mentions coverage write failed: {e}", file=sys.stderr)

    try:
        if len(gh_result) > 0:
            gh_entities = gh_result.select("entity_id").unique().height
        else:
            gh_entities = 0
        write_coverage(
            source="gh_hourly_activity",
            run_id=run_id,
            rows_ingested=gh_total,
            entities_covered=gh_entities,
            observed_at_min=observed_at,
            observed_at_max=observed_at,
        )
    except Exception as e:
        print(
            f"[signals] WARNING: gh_hourly_activity coverage write failed: {e}",
            file=sys.stderr,
        )

    return 0


def _to_utc(value):
    """Normalise a polars week value (Date / Datetime naive or aware) to
    UTC-aware datetime.  Returns None if value is None.
    """
    if value is None:
        return None
    if isinstance(value, datetime):
        if value.tzinfo is None:
            return value.replace(tzinfo=timezone.utc)
        return value.astimezone(timezone.utc)
    # date (no tzinfo) — week buckets land as date when truncated at '1w'.
    return datetime(value.year, value.month, value.day, tzinfo=timezone.utc)


if __name__ == "__main__":
    sys.exit(main())

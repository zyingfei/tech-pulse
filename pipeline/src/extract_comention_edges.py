#!/usr/bin/env python3
"""Extract co-mention edges from Hacker News post titles.

Matches resolved entity names and aliases against HN titles.
When two or more entities appear in the same title, emit
commonly_mentioned_with edges.

Output: data/edges/comention_edges.parquet

Matching strategy — 100% Polars/Rust, zero Python iteration over titles:
  1. Single-word entities  → tokenize → hash join (O(words))
  2. Phrase entities       → str.extract_all regex (small pattern set)
  3. Pair counting         → self-join on row index, group_by, count
"""

import os
import re
import sys
from pathlib import Path

import polars as pl

ROOT_DIR = Path(__file__).resolve().parents[2]
DATA_DIR = ROOT_DIR / "data"

MIN_COMENTION = 2
MIN_NAME_LENGTH = 3

# Minimum number of distinct data sources an entity must appear in before its
# names are added to the co-mention lookup.  Source diversity is a stronger
# signal than any hardcoded list: a single-source entity (e.g. a low-quality
# npm package named "with" that only appears in deps.dev) is unlikely to be a
# meaningful tech signal, while a real technology typically appears in Wikidata
# AND deps.dev AND GitHub AND HN discussion.
MIN_SOURCE_COUNT = 2

CASE_SENSITIVE_NAMES = {
    "go", "rust", "swift", "dart", "ruby", "julia", "scala",
    "spring", "flask", "express", "next", "vue", "react",
    "kafka", "redis", "docker", "ansible", "terraform",
}

# Common English words that should never be treated as tech entities.
# These appear as single-word entity names/aliases (e.g. npm packages, generic
# Wikidata labels) and produce noisy co-mention edges when matched against titles.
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
        # Source diversity gate: skip entities seen in fewer than MIN_SOURCE_COUNT
        # distinct sources.  This is an evidence-based signal — real technologies
        # typically appear across multiple ingestion sources (Wikidata, deps.dev,
        # GitHub, HN) while low-quality entities (common English words that happen
        # to be npm package names, obscure stubs) usually appear in only one.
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
        f"[comen] {len(name_to_eid)} names: "
        f"{len(cs_words)} CS-word + {len(ci_words)} CI-word + {len(phrases)} phrases"
    )
    return ci_word_df, cs_word_df, phrase_pat, phrase_eid_df


def _extract_entity_lists(
    df: pl.DataFrame,
    ci_word_df: pl.DataFrame,
    cs_word_df: pl.DataFrame,
    phrase_pat: str | None,
    phrase_eid_df: pl.DataFrame,
) -> pl.DataFrame:
    """Return df with an 'entities' List[Utf8] column — hybrid hash-join + phrase-regex."""
    df_indexed = df.with_row_index("_row")
    per_row_frames = []

    # 1. CI single-word: lowercase tokenize → hash join
    if len(ci_word_df) > 0:
        per_row_frames.append(
            df_indexed
            .select([
                pl.col("_row"),
                pl.col("title").fill_null("").str.to_lowercase()
                  .str.extract_all(r"\w+").alias("tokens"),
            ])
            .explode("tokens")
            .filter(pl.col("tokens").is_not_null())
            .join(ci_word_df, left_on="tokens", right_on="token_lower", how="inner")
            .group_by("_row")
            .agg(pl.col("entity_id").unique())
        )

    # 2. CS single-word: original-case tokenize → exact join
    if len(cs_word_df) > 0:
        per_row_frames.append(
            df_indexed
            .select([
                pl.col("_row"),
                pl.col("title").fill_null("").str.extract_all(r"\w+").alias("tokens"),
            ])
            .explode("tokens")
            .filter(pl.col("tokens").is_not_null())
            .join(cs_word_df, left_on="tokens", right_on="token", how="inner")
            .group_by("_row")
            .agg(pl.col("entity_id").unique())
        )

    # 3. CI phrases: batched regex extract_all.
    # The Rust regex engine has a 10 MB compiled DFA limit; a large alternation
    # can exceed it. Chunk the phrase list so each individual regex compiles cleanly.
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
            per_row_frames.append(
                df_indexed
                .select([
                    pl.col("_row"),
                    pl.col("title").fill_null("").str.extract_all(batch_pat).alias("matches"),
                ])
                .explode("matches")
                .filter(pl.col("matches").is_not_null())
                .with_columns(pl.col("matches").str.to_lowercase().alias("name_lower"))
                .join(batch_eid, on="name_lower", how="inner")
                .group_by("_row")
                .agg(pl.col("entity_id").unique())
            )

    if not per_row_frames:
        return df.with_columns(pl.lit(None).cast(pl.List(pl.Utf8)).alias("entities"))

    combined = per_row_frames[0]
    for other in per_row_frames[1:]:
        combined = (
            combined.join(other, on="_row", how="full", coalesce=True, suffix="_b")
            .with_columns(
                pl.concat_list(
                    pl.col("entity_id").fill_null([]),
                    pl.col("entity_id_b").fill_null([]),
                ).list.unique().alias("entity_id")
            )
            .drop("entity_id_b")
        )

    return (
        df_indexed
        .join(combined, on="_row", how="left")
        .rename({"entity_id": "entities"})
        .drop("_row")
    )


def _count_pairs(df_hn: pl.DataFrame) -> pl.DataFrame:
    """Count co-mention pairs via Polars self-join — zero Python iteration.

    Strategy: explode entity list → self-join on row index → filter a < b
    (canonical ordering eliminates duplicates) → group_by → count.

    Returns DataFrame(entity_a, entity_b, count) for pairs with count >= MIN_COMENTION.
    """
    df_exploded = (
        df_hn
        .with_row_index("_row")
        .filter(pl.col("entities").list.len() >= 2)
        .explode("entities")
        .filter(pl.col("entities").is_not_null())
        .rename({"entities": "entity_a"})
    )

    print(f"[comen] {len(df_exploded)} entity-row slots — self-joining for pairs...")

    return (
        df_exploded
        .join(df_exploded.rename({"entity_a": "entity_b"}), on="_row", how="inner")
        .filter(pl.col("entity_a") < pl.col("entity_b"))   # canonical order, no self-pairs
        .group_by(["entity_a", "entity_b"])
        .agg(pl.len().alias("count"))
        .filter(pl.col("count") >= MIN_COMENTION)
    )


def main() -> int:
    snapshot_path = Path(os.getenv("ENTITY_SNAPSHOT_PATH", str(DATA_DIR / "entity_snapshot.parquet")))
    hn_path = Path(os.getenv("HN_SIGNALS_PATH", str(DATA_DIR / "discussion_signals.parquet")))
    output_path = Path(os.getenv("OUTPUT_PATH", str(DATA_DIR / "edges" / "comention_edges.parquet")))

    if not snapshot_path.exists():
        print(f"[comen] entity snapshot not found: {snapshot_path}", file=sys.stderr)
        return 1
    if not hn_path.exists():
        print(f"[comen] HN signals not found: {hn_path}", file=sys.stderr)
        return 1

    print("[comen] building entity lookup...")
    ci_word_df, cs_word_df, phrase_pat, phrase_eid_df = _build_lookup(snapshot_path)

    print("[comen] reading HN titles...")
    df_hn = pl.read_parquet(hn_path).select(["title"]).filter(pl.col("title").is_not_null())
    print(f"[comen] {len(df_hn)} HN posts — extracting entity matches...")

    df_hn = _extract_entity_lists(df_hn, ci_word_df, cs_word_df, phrase_pat, phrase_eid_df)

    df_pairs = _count_pairs(df_hn)
    print(f"[comen] {len(df_pairs)} unique co-mention pairs (>= {MIN_COMENTION})")

    _EMPTY = {
        "from_entity_id": pl.Series([], dtype=pl.Utf8),
        "to_entity_id": pl.Series([], dtype=pl.Utf8),
        "relation_type": pl.Series([], dtype=pl.Utf8),
        "weight": pl.Series([], dtype=pl.Float64),
        "source": pl.Series([], dtype=pl.Utf8),
    }

    if len(df_pairs) == 0:
        print("[comen] no co-mention edges found after filtering")
        df_edges = pl.DataFrame(_EMPTY)
    else:
        max_count = df_pairs["count"].max()
        weight = (pl.col("count") / max_count).round(4).alias("weight")
        relation = pl.lit("commonly_mentioned_with").alias("relation_type")
        source = pl.lit("hn").alias("source")

        # Bidirectional edges via union — pure Polars, no Python row loop
        df_edges = pl.concat([
            df_pairs.select(
                pl.col("entity_a").alias("from_entity_id"),
                pl.col("entity_b").alias("to_entity_id"),
                relation, weight, source,
            ),
            df_pairs.select(
                pl.col("entity_b").alias("from_entity_id"),
                pl.col("entity_a").alias("to_entity_id"),
                relation, weight, source,
            ),
        ])

    output_path.parent.mkdir(parents=True, exist_ok=True)
    df_edges.write_parquet(output_path)
    print(f"[comen] ✅ {len(df_edges)} co-mention edges → {output_path}")
    return 0


if __name__ == "__main__":
    sys.exit(main())

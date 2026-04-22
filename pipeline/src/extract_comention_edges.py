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
import yaml

from _io_utils import EmptyParquetError, load_parquet_any

ROOT_DIR = Path(__file__).resolve().parents[2]
DATA_DIR = ROOT_DIR / "data"
CURATED_ALIASES_PATH = ROOT_DIR / "data" / "seeds" / "curated_aliases.yaml"

MIN_COMENTION = 2
MIN_NAME_LENGTH = 3

# Minimum number of distinct data sources an entity must appear in before its
# names are added to the co-mention lookup.  Source diversity is a stronger
# signal than any hardcoded list: a single-source entity (e.g. a low-quality
# npm package named "with" that only appears in deps.dev) is unlikely to be a
# meaningful tech signal, while a real technology typically appears in Wikidata
# AND deps.dev AND GitHub AND HN discussion.
#
# Exceptions — an entity bypasses the source-count gate when ANY hold:
#   1. It has a curated seed (data/seeds/curated_aliases.yaml canonical_name
#      matches the display_name) — those are hand-audited essentials.
#   2. It is backed by Wikidata (source_records contains `wikidata:*` — the
#      structural QID anchor outweighs a single-source gate miss).
# Single-source junk still falls through.
MIN_SOURCE_COUNT = 2

# Publication cap for the homelab_full profile. Exceeding this implies the
# eligibility gate blew open — we fail the step rather than load corrupt
# candidate edges into serving. Smoke/homelab_small keep a warn-only path
# so local iteration stays fast.
EDGE_PUBLICATION_CAP = 500_000


class EdgeCapExceededError(RuntimeError):
    """Raised in homelab_full when the edge count exceeds EDGE_PUBLICATION_CAP."""

CASE_SENSITIVE_NAMES = {
    "go", "rust", "swift", "dart", "ruby", "julia", "scala",
    "spring", "flask", "express", "next", "vue", "react",
    "kafka", "redis", "docker", "ansible", "terraform",
}

_WORD_RE = re.compile(r"^\w+$")


def _name_variants(name: str) -> set[str]:
    """Punctuation-tolerant variants so "Argo CD" / "argo-cd" / "argocd" unify.

    Mirrors extract_cooccurrence_edges._name_variants; kept local to avoid
    a cross-module import inside the pipeline Prefect task sandbox.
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


def _load_curated_canonicals(path: Path) -> set[str]:
    """Return the set of canonical_names (lowercased) from curated_aliases.yaml.

    Used to bypass the MIN_SOURCE_COUNT gate: a provenance signal stronger than
    source diversity for long-tail acronyms (AWS → Amazon Web Services) that may
    only appear in Wikidata. Missing file is tolerated — returns empty set so
    test environments without a seed file still work.
    """
    if not path.exists():
        return set()
    with open(path) as f:
        data = yaml.safe_load(f) or {}
    raw_aliases = data.get("aliases") or []
    out: set[str] = set()
    for entry in raw_aliases:
        if not isinstance(entry, dict):
            continue
        canonical = entry.get("canonical")
        if canonical:
            out.add(str(canonical).strip().lower())
    return out


def _has_wikidata_backing(row: dict) -> bool:
    """True if any of this cluster's source records comes from Wikidata.

    Wikidata backing means the entity has a QID anchor — a stronger signal than
    source-count gate. Checks both `sources` (list of source types) and
    `source_records` (strings of form `wikidata:Qxxx`) to be robust against
    schema drift between snapshot versions.
    """
    sources = row.get("sources") or []
    if "wikidata" in sources:
        return True
    source_records = row.get("source_records") or []
    return any(str(sr).startswith("wikidata:") for sr in source_records)


def _build_lookup(snapshot_path: Path, curated_canonicals: set[str]):
    """Partition entity names into three lookup structures.

    Returns:
        ci_word_df:    DataFrame(token_lower, entity_id)
        cs_word_df:    DataFrame(token, entity_id)
        phrase_pat:    str | None
        phrase_eid_df: DataFrame(name_lower, entity_id)

    Variant expansion: each entity contributes multiple lookup keys
    derived from canonical_name + display_name + aliases via
    _name_variants (hyphen-removed, space-removed, etc.).  Without this,
    curated entries like argo-cd / argocd never match the "Argo CD" that
    HN titles typically use.
    """
    df = pl.read_parquet(snapshot_path)
    name_to_eid: dict[str, str] = {}

    skipped_low_source = 0
    admitted_via_curated = 0
    admitted_via_wikidata = 0

    for row in df.iter_rows(named=True):
        # Source diversity gate: skip entities seen in fewer than MIN_SOURCE_COUNT
        # distinct sources.  This is an evidence-based signal — real technologies
        # typically appear across multiple ingestion sources (Wikidata, deps.dev,
        # GitHub, HN) while low-quality entities (common English words that happen
        # to be npm package names, obscure stubs) usually appear in only one.
        #
        # Loosened: entities bypass the gate when they have a curated seed (the
        # display_name / canonical_name appears in curated_aliases.yaml) OR are
        # backed by a Wikidata QID. Both are stronger provenance signals than
        # raw source count and recover long-tail acronyms like AWS/gRPC that
        # may only surface in one source.
        sources = row.get("sources") or []
        is_curated_source = "curated" in sources
        source_count = int(row.get("source_count") or 0)

        # Curated seed match: yaml.canonical vs this cluster's display_name /
        # canonical_name, lowercased to match the yaml entries.
        display_lower = str(row.get("display_name") or "").strip().lower()
        canonical_lower = str(row.get("canonical_name") or "").strip().lower()
        has_curated_seed = (
            is_curated_source
            or display_lower in curated_canonicals
            or canonical_lower in curated_canonicals
        )
        has_wikidata_qid = _has_wikidata_backing(row)

        if source_count < MIN_SOURCE_COUNT and not (has_curated_seed or has_wikidata_qid):
            skipped_low_source += 1
            continue

        if source_count < MIN_SOURCE_COUNT:
            if has_curated_seed:
                admitted_via_curated += 1
            elif has_wikidata_qid:
                admitted_via_wikidata += 1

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
        f"[comen] {len(name_to_eid)} names: "
        f"{len(cs_words)} CS-word + {len(ci_words)} CI-word + {len(phrases)} phrases "
        f"(skipped_low_source={skipped_low_source}, "
        f"admitted_via_curated={admitted_via_curated}, "
        f"admitted_via_wikidata={admitted_via_wikidata})"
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


def _enforce_edge_cap(edge_count: int, profile: str) -> None:
    """Fail in homelab_full when the edge count exceeds EDGE_PUBLICATION_CAP.

    smoke / homelab_small dev profiles get a warning only — we prefer fast
    iteration over publication safety locally.
    """
    if edge_count <= EDGE_PUBLICATION_CAP:
        return
    msg = (
        f"[comen] edge count {edge_count} exceeds publication cap "
        f"{EDGE_PUBLICATION_CAP} (corpus_profile={profile})"
    )
    if profile == "homelab_full":
        raise EdgeCapExceededError(msg)
    print(f"{msg} — WARNING (dev profile, continuing)")


def main() -> int:
    snapshot_path = Path(os.getenv("ENTITY_SNAPSHOT_PATH", str(DATA_DIR / "entity_snapshot.parquet")))
    hn_path = Path(os.getenv("HN_SIGNALS_PATH", str(DATA_DIR / "discussion_signals.parquet")))
    output_path = Path(os.getenv("OUTPUT_PATH", str(DATA_DIR / "edges" / "comention_edges.parquet")))
    curated_path = Path(os.getenv("CURATED_ALIASES_PATH", str(CURATED_ALIASES_PATH)))
    corpus_profile = os.getenv("TECHPULSE_CORPUS_PROFILE", "smoke").strip() or "smoke"

    if not snapshot_path.exists():
        print(f"[comen] entity snapshot not found: {snapshot_path}", file=sys.stderr)
        return 1
    if not hn_path.exists():
        print(f"[comen] HN signals not found: {hn_path}", file=sys.stderr)
        return 1

    curated_canonicals = _load_curated_canonicals(curated_path)
    print(f"[comen] loaded {len(curated_canonicals)} curated canonical names")

    print("[comen] building entity lookup...")
    ci_word_df, cs_word_df, phrase_pat, phrase_eid_df = _build_lookup(
        snapshot_path, curated_canonicals
    )

    print("[comen] reading HN titles...")
    try:
        df_hn = load_parquet_any(hn_path).select(["title"]).filter(pl.col("title").is_not_null())
    except EmptyParquetError as e:
        print(f"[comen] HN parquet empty — no co-mention edges to extract: {e}")
        return 0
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

    _enforce_edge_cap(len(df_edges), corpus_profile)

    output_path.parent.mkdir(parents=True, exist_ok=True)
    df_edges.write_parquet(output_path)
    print(f"[comen] ✅ {len(df_edges)} co-mention edges → {output_path}")
    return 0


if __name__ == "__main__":
    sys.exit(main())

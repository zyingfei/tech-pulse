#!/usr/bin/env python3
"""Resolve canonical technology entities from the batch source snapshots."""

from __future__ import annotations

import hashlib
import os
import re
import sys
import unicodedata
import uuid
from collections import Counter, defaultdict
from dataclasses import dataclass
from datetime import date
from functools import lru_cache
from pathlib import Path

import duckdb
import polars as pl
import yaml
from rapidfuzz import fuzz
from splink import DuckDBAPI, Linker, SettingsCreator, block_on, comparison_library as cl
from wordfreq import zipf_frequency

ROOT_DIR = Path(__file__).resolve().parents[2]
DATA_DIR = ROOT_DIR / "data"
# Seeds live OUTSIDE /app/data in the pipeline container (that path is
# PVC-mounted and shadows image-baked files); resolve via env var.
SEEDS_DIR = Path(os.getenv("TECHPULSE_SEEDS_DIR") or (DATA_DIR / "seeds"))
STOP_PHRASES_PATH = Path(
    os.getenv("ENTITY_STOP_PHRASES_PATH") or (SEEDS_DIR / "entity_stop_phrases.yaml")
)

DEFAULT_SNAPSHOT_PATH = Path(os.getenv("ENTITY_SNAPSHOT_PATH", DATA_DIR / "entity_snapshot.parquet"))
DEFAULT_ALIAS_PATH = Path(os.getenv("ENTITY_ALIAS_PATH", DATA_DIR / "entity_aliases.parquet"))
DEFAULT_AUDIT_PATH = Path(os.getenv("ENTITY_AUDIT_PATH", DATA_DIR / "entity_resolution_pairs.parquet"))

SOURCE_PRIORITY = {
    # Curated seeds rank above Wikidata so their display_name / aliases win
    # on tie-breaks during clustering.  Essential entities missing from
    # Wikidata (specs, standards) enter the catalog through here.
    "curated": 0,
    "wikidata": 1,
    "github": 2,
    "depsdev": 3,
    "survey": 4,
}

TRUSTED_SINGLE_TOKEN_PROVENANCE_SOURCES = frozenset({"curated", "wikidata", "depsdev"})
COMMON_ENGLISH_WORD_ZIPF_THRESHOLD = 4.0
# `wordfreq` misses a couple of the observed Dockerfile/shell leak tokens
# just below the Zipf cutoff. Keep the dictionary gate as the primary signal,
# and use this tiny fallback only for those known near-threshold false negatives.
COMMON_ENGLISH_WORD_FALLBACK_REJECTS = frozenset({"cli", "compose"})

SPECIAL_DISPLAY_OVERRIDES = {
    "react": "React",
    "vue": "Vue",
    "next js": "Next.js",
    "nextjs": "Next.js",
    "node js": "Node.js",
    "nodejs": "Node.js",
    "angular": "Angular",
    "angular js": "AngularJS",
    "angularjs": "AngularJS",
    "svelte": "Svelte",
    "express": "Express",
    "axios": "Axios",
    "lodash": "Lodash",
    "typescript": "TypeScript",
    "javascript": "JavaScript",
    "webpack": "Webpack",
    "vite": "Vite",
    "tailwind css": "Tailwind CSS",
    "tailwindcss": "Tailwind CSS",
    "pandas": "pandas",
    "polars": "Polars",
    "numpy": "NumPy",
    "fastapi": "FastAPI",
    "flask": "Flask",
    "django": "Django",
    "requests": "requests",
    "scikit learn": "scikit-learn",
    "scikitlearn": "scikit-learn",
    "torch": "PyTorch",
    "pytorch": "PyTorch",
    "transformers": "Transformers",
    "spring boot": "Spring Boot",
    "spring boot starter": "Spring Boot Starter",
    "sqlalchemy": "SQLAlchemy",
    "graphql": "GraphQL",
    "postgresql": "PostgreSQL",
    "mongodb": "MongoDB",
    "kubernetes": "Kubernetes",
    "docker": "Docker",
    "redis": "Redis",
    "linux": "Linux",
    "perl": "Perl",
    "lua": "Lua",
    "ruby": "Ruby",
    "java": "Java",
    "sql": "SQL",
    "html": "HTML",
    "css": "CSS",
    "xml": "XML",
    "json": "JSON",
    "yaml": "YAML",
    "grpc": "gRPC",
    "api": "API",
    "cli": "CLI",
    "sdk": "SDK",
    "ui": "UI",
    "ml": "ML",
    "ai": "AI",
    "db": "DB",
    "asp net": "ASP.NET",
    "aspnet": "ASP.NET",
    "c sharp": "C#",
    "csharp": "C#",
    "f sharp": "F#",
    "fsharp": "F#",
    "c plus plus": "C++",
    "cplusplus": "C++",
    "dot net": ".NET",
    "dotnet": ".NET",
}

SPECIAL_VARIANT_OVERRIDES = {
    "react": {"reactjs"},
    "react js": {"react"},
    "reactjs": {"react"},
    "vue js": {"vue"},
    "vuejs": {"vue"},
    "next js": {"next", "nextjs"},
    "nextjs": {"next"},
    "node js": {"node", "nodejs"},
    "nodejs": {"node"},
    "angular js": {"angular"},
    "angularjs": {"angular"},
    "tailwind css": {"tailwind", "tailwindcss"},
    "tailwindcss": {"tailwind"},
    "scikit learn": {"scikitlearn"},
    "scikitlearn": {"scikit-learn"},
    "asp net": {"aspnet"},
    "aspnet": set(),
    "c sharp": {"csharp"},
    "csharp": set(),
    "f sharp": {"fsharp"},
    "fsharp": set(),
    "c plus plus": {"cpp", "cplusplus"},
    "cplusplus": {"cpp"},
    "spring boot starter": {"springboot", "springbootstarter"},
    "dot net": {"dotnet"},
}

GENERIC_LABELS = {
    "programming language",
    "software library",
    "software framework",
    "framework",
    "library",
    "database",
    "platform",
    "tool",
    "package",
    "technology",
    "software",
    "language",
}

GENERIC_SUFFIXES = (
    "programming language",
    "software library",
    "software framework",
    "language",
    "library",
    "framework",
    "database",
    "platform",
    "tool",
    "package",
    "runtime",
)

PLACEHOLDER_PATTERNS = (
    re.compile(r"^q\d+$", re.IGNORECASE),
    re.compile(r"^(unknown|n/?a|null|none|tbd|todo)$", re.IGNORECASE),
)


@lru_cache(maxsize=1)
def _load_stop_phrases() -> tuple[tuple[str, ...], tuple[re.Pattern[str], ...]]:
    """Read entity_stop_phrases.yaml once and cache the compiled rules.

    Returns ``(literals, regexes)``. Returns empty tuples when the file is
    missing so test fixtures that don't carry the seeds still resolve.

    Literals are lowercased; regex patterns are compiled IGNORECASE.
    """
    if not STOP_PHRASES_PATH.exists():
        return tuple(), tuple()
    try:
        with open(STOP_PHRASES_PATH) as fh:
            doc = yaml.safe_load(fh) or {}
    except Exception as exc:  # malformed YAML — loud, but non-fatal
        print(f"WARN: failed to load stop phrases from {STOP_PHRASES_PATH}: {exc}")
        return tuple(), tuple()
    literals = tuple(
        str(p).strip().lower() for p in (doc.get("stop_phrases") or []) if p
    )
    compiled: list[re.Pattern[str]] = []
    for pat in doc.get("stop_regex") or []:
        if not pat:
            continue
        try:
            compiled.append(re.compile(pat, re.IGNORECASE))
        except re.error:
            continue
    return literals, tuple(compiled)


def matches_stop_phrase(label: str | None) -> bool:
    """True when a candidate label should be dropped before cluster formation.

    Mirrors cleanup_phantom_entities.matches_stop so the ingest-time and
    cleanup-time gates behave identically.
    """
    if not label:
        return False
    lower = str(label).strip().lower()
    if not lower:
        return False
    literals, regexes = _load_stop_phrases()
    for phrase in literals:
        if not phrase:
            continue
        if lower == phrase or phrase in lower:
            return True
    for pattern in regexes:
        if pattern.search(str(label)):
            return True
    return False


def has_high_confidence_provenance(source: str) -> bool:
    """Return True when a source carries strong identity provenance."""
    return source in TRUSTED_SINGLE_TOKEN_PROVENANCE_SOURCES


@lru_cache(maxsize=50000)
def english_zipf_frequency(normalized_name: str) -> float:
    """Return the cached English Zipf frequency for a normalized token."""
    if not normalized_name or "-" in normalized_name:
        return 0.0
    return float(zipf_frequency(normalized_name, "en"))


def should_reject_single_token_common_word(*, normalized_name: str, source: str) -> bool:
    """Reject single-token common English words unless provenance is trusted."""
    if not normalized_name or "-" in normalized_name:
        return False
    if has_high_confidence_provenance(source):
        return False
    if normalized_name in COMMON_ENGLISH_WORD_FALLBACK_REJECTS:
        return True
    return english_zipf_frequency(normalized_name) >= COMMON_ENGLISH_WORD_ZIPF_THRESHOLD


@dataclass(frozen=True)
class SourceFrame:
    """One source parquet and the normalized records derived from it."""

    name: str
    path: Path
    frame: pl.DataFrame


class UnionFind:
    """Simple union-find for cluster construction."""

    def __init__(self, items: list[str]) -> None:
        self.parent = {item: item for item in items}
        self.rank = {item: 0 for item in items}

    def find(self, item: str) -> str:
        parent = self.parent[item]
        if parent != item:
            self.parent[item] = self.find(parent)
        return self.parent[item]

    def union(self, left: str, right: str) -> None:
        root_left = self.find(left)
        root_right = self.find(right)
        if root_left == root_right:
            return
        if self.rank[root_left] < self.rank[root_right]:
            root_left, root_right = root_right, root_left
        self.parent[root_right] = root_left
        if self.rank[root_left] == self.rank[root_right]:
            self.rank[root_left] += 1


def unique_preserve_order(items: list[str]) -> list[str]:
    """Deduplicate values while preserving first-seen order."""
    seen: set[str] = set()
    result: list[str] = []
    for item in items:
        if not item:
            continue
        if item in seen:
            continue
        seen.add(item)
        result.append(item)
    return result


def clean_label(text: str | None) -> str:
    """Normalize whitespace and remove leading/trailing cruft."""
    if text is None:
        return ""
    return " ".join(str(text).strip().split())


@lru_cache(maxsize=50000)
def normalize_for_similarity(text: str | None) -> str:
    """Create a comparison-friendly, lowercase string."""
    if text is None:
        return ""

    value = unicodedata.normalize("NFKD", str(text))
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
    return " ".join(value.split())


def slugify_name(text: str | None) -> str:
    """Turn a label into a hyphenated slug."""
    normalized = normalize_for_similarity(text)
    return normalized.replace(" ", "-")


def compact_name(text: str | None) -> str:
    """Remove separators while keeping the semantic characters."""
    return normalize_for_similarity(text).replace(" ", "")


def is_placeholder_label(text: str | None) -> bool:
    """Return True for obviously broken or placeholder labels."""
    normalized = normalize_for_similarity(text)
    if not normalized:
        return True
    if normalized in GENERIC_LABELS:
        return True
    return any(pattern.match(normalized) for pattern in PLACEHOLDER_PATTERNS)


def is_generic_label(text: str | None) -> bool:
    """Return True for labels that are too generic to canonicalize."""
    return normalize_for_similarity(text) in GENERIC_LABELS


def strip_generic_suffix(text: str | None) -> str:
    """Drop common generic suffixes like 'programming language'."""
    cleaned = clean_label(text)
    normalized = normalize_for_similarity(cleaned)
    for suffix in GENERIC_SUFFIXES:
        if normalized.endswith(suffix):
            stripped = normalized[: -len(suffix)].strip()
            if stripped:
                return stripped
    return ""


def display_candidate_variants(text: str | None) -> list[str]:
    """Generate readable display variants for a label."""
    cleaned = clean_label(text)
    if not cleaned:
        return []

    candidates: list[str] = [cleaned]
    normalized = normalize_for_similarity(cleaned)
    compact = compact_name(cleaned)
    slug = slugify_name(cleaned)
    for key in (normalized, compact, slug):
        override = SPECIAL_DISPLAY_OVERRIDES.get(key)
        if override:
            candidates.append(override)

    stripped = strip_generic_suffix(cleaned)
    if stripped and len(stripped) > 3 and stripped not in candidates:
        candidates.append(stripped)
        for key in (stripped, stripped.replace(" ", ""), stripped.replace(" ", "-")):
            override = SPECIAL_DISPLAY_OVERRIDES.get(key)
            if override:
                candidates.append(override)

    if cleaned.islower() and len(cleaned) > 1 and " " not in cleaned and "-" not in cleaned and "." not in cleaned:
        candidates.append(cleaned.capitalize())

    return unique_preserve_order(candidates)


def matching_variants_for_label(text: str | None) -> list[str]:
    """Generate comparison keys for a label."""
    cleaned = clean_label(text)
    if not cleaned:
        return []

    normalized = normalize_for_similarity(cleaned)
    variants: list[str] = []

    for key in (normalized, normalized.replace(" ", ""), normalized.replace(" ", "-")):
        variants.append(key)

    stripped = strip_generic_suffix(cleaned)
    if stripped and len(stripped) > 3 and stripped != normalized:
        variants.extend([stripped, stripped.replace(" ", ""), stripped.replace(" ", "-")])

    override = SPECIAL_VARIANT_OVERRIDES.get(normalized)
    if override:
        variants.extend(sorted(override))

    override = SPECIAL_VARIANT_OVERRIDES.get(normalized.replace(" ", ""))
    if override:
        variants.extend(sorted(override))

    override = SPECIAL_VARIANT_OVERRIDES.get(normalized.replace(" ", "-"))
    if override:
        variants.extend(sorted(override))

    return unique_preserve_order([normalize_for_similarity(variant) for variant in variants if variant])


def candidate_display_score(label: str, source: str) -> float:
    """Heuristic score for selecting the most readable label."""
    cleaned = clean_label(label)
    normalized = normalize_for_similarity(cleaned)
    if not cleaned or is_placeholder_label(cleaned) or is_generic_label(normalized):
        return -1_000.0

    score = 0.0
    score += max(0.0, 18.0 - len(normalized)) / 6.0
    score += max(0, 6 - len(normalized.split())) * 0.3
    score += (len(SOURCE_PRIORITY) - SOURCE_PRIORITY.get(source, len(SOURCE_PRIORITY))) * 0.5

    if cleaned in SPECIAL_DISPLAY_OVERRIDES.values():
        score += 6.0
    if any(char.isupper() for char in cleaned):
        score += 1.5
    if any(char in cleaned for char in ".-+#"):
        score += 2.0
    if cleaned.isupper() and len(cleaned) <= 8:
        score += 3.0
    if cleaned == cleaned.title() and " " not in cleaned:
        score += 0.75
    if normalized in {"c", "r", "go", "sql", "html", "css", "xml", "json", "yaml", "grpc", "api", "cli", "sdk", "ui", "ml", "ai", "db"}:
        score += 2.0
    return score


def choose_best_display_label(labels: list[str], source: str) -> str | None:
    """Pick the best human-readable label from a set of candidates."""
    candidates: list[str] = []
    for label in labels:
        candidates.extend(display_candidate_variants(label))

    candidates = unique_preserve_order(candidates)
    if not candidates:
        return None

    best_label = None
    best_score = float("-inf")
    for candidate in candidates:
        score = candidate_display_score(candidate, source)
        if score > best_score:
            best_label = candidate
            best_score = score
    return best_label


def parse_aliases(raw_aliases: str | None) -> list[str]:
    """Split a pipe-separated alias field into a cleaned list."""
    if not raw_aliases:
        return []
    return [clean_label(alias) for alias in str(raw_aliases).split("|") if clean_label(alias)]


def coerce_date(value: object) -> date | None:
    """Convert mixed date-like values into a date object."""
    if value in (None, ""):
        return None
    if isinstance(value, date):
        return value
    try:
        if hasattr(value, "year") and hasattr(value, "month") and hasattr(value, "day"):
            return date(int(value.year), int(value.month), int(value.day))
    except Exception:
        pass
    text = clean_label(str(value))
    if not text:
        return None
    try:
        return date.fromisoformat(text[:10])
    except ValueError:
        return None


def source_rank(source: str) -> int:
    """Return an integer priority for a source."""
    return SOURCE_PRIORITY.get(source, len(SOURCE_PRIORITY))


def record_label_candidates(record: dict[str, object]) -> list[str]:
    """Collect all human-facing labels for a record."""
    labels: list[str] = [record.get("primary_name", "")]
    labels.extend(record.get("display_aliases", []))
    return unique_preserve_order([clean_label(label) for label in labels if clean_label(label)])


def build_record(
    *,
    source: str,
    source_entity_id: str,
    raw_name: str | None,
    display_name: str | None,
    aliases: list[str] | None = None,
    description: str | None = None,
    entity_type: str | None = None,
    first_seen: date | None = None,
    popularity_score: float = 0.0,
    homepage_url: str | None = None,
    repository_url: str | None = None,
) -> dict[str, object] | None:
    """Normalize one source row into the common record schema."""
    raw_name = clean_label(raw_name)
    display_name = clean_label(display_name)
    aliases = [clean_label(alias) for alias in (aliases or []) if clean_label(alias)]

    label_pool = unique_preserve_order([display_name, raw_name, *aliases])
    display_aliases = unique_preserve_order(
        [
            candidate
            for label in label_pool
            for candidate in display_candidate_variants(label)
            if candidate and not is_placeholder_label(candidate) and not is_generic_label(candidate)
        ]
    )
    if not display_aliases:
        return None

    primary_name = choose_best_display_label(display_aliases, source)
    if not primary_name:
        return None

    normalized_name = slugify_name(primary_name)
    if not normalized_name or is_placeholder_label(normalized_name) or is_generic_label(normalized_name):
        return None

    # Ingest-time phantom suppression — reject obvious non-entity phrases
    # before they enter the cluster. Mirrors the serving-time filter on
    # `technology.suppressed_at` so we prevent re-materializing what the
    # cleanup script suppresses. Runs against both the normalized form and
    # the human-facing primary_name to catch patterns defined either way
    # in entity_stop_phrases.yaml.
    if matches_stop_phrase(normalized_name) or matches_stop_phrase(primary_name):
        return None

    if should_reject_single_token_common_word(normalized_name=normalized_name, source=source):
        return None

    name_variants = unique_preserve_order(
        [
            variant
            for label in label_pool
            for variant in matching_variants_for_label(label)
            if variant and not is_placeholder_label(variant) and not is_generic_label(variant)
        ]
    )
    if not name_variants:
        return None

    return {
        "unique_id": f"{source}:{source_entity_id}",
        "source": source,
        "source_entity_id": source_entity_id,
        "primary_name": primary_name,
        "normalized_name": normalized_name,
        "name_prefix_4": normalized_name[:4],
        "display_aliases": display_aliases,
        "name_variants": name_variants,
        "description": clean_label(description),
        "type": clean_label(entity_type),
        "first_seen": first_seen,
        "popularity_score": float(popularity_score),
        "source_priority": source_rank(source),
        "homepage_url": (homepage_url or "").strip(),
        "repository_url": (repository_url or "").strip(),
    }


def normalize_curated(frame: pl.DataFrame) -> tuple[list[dict[str, object]], int]:
    """Normalize the curated essentials snapshot.

    Curated seeds live in data/seeds/curated_entities.yaml and are lifted
    into data/curated_entities.parquet by ingest_curated.py.  They carry
    the same minimum columns Wikidata produces so build_record can lift
    them into the common resolution record shape.

    Curated rows get a high popularity_score so their display_name and
    aliases win the choose_cluster_display_label tie-break when the same
    entity also comes from Wikidata.
    """
    records: list[dict[str, object]] = []
    skipped = 0
    for row in frame.iter_rows(named=True):
        aliases = parse_aliases(row.get("aliases"))
        record = build_record(
            source="curated",
            source_entity_id=str(row.get("canonical_name") or ""),
            raw_name=row.get("display_name"),
            display_name=row.get("display_name"),
            aliases=aliases,
            description=row.get("description"),
            entity_type=row.get("type"),
            popularity_score=100.0,
            homepage_url=row.get("homepage_url"),
            repository_url=row.get("repository_url"),
        )
        if record is None:
            skipped += 1
            continue
        records.append(record)
    return records, skipped


def normalize_wikidata(frame: pl.DataFrame) -> tuple[list[dict[str, object]], int]:
    """Normalize the Wikidata snapshot."""
    records: list[dict[str, object]] = []
    skipped = 0
    for row in frame.iter_rows(named=True):
        aliases = parse_aliases(row.get("aliases"))
        record = build_record(
            source="wikidata",
            source_entity_id=str(row.get("wd_id") or ""),
            raw_name=row.get("display_name"),
            display_name=row.get("display_name"),
            aliases=aliases,
            description=row.get("description"),
            entity_type=row.get("type"),
            popularity_score=1.0,
            homepage_url=row.get("homepage_url"),
            repository_url=row.get("repository_url"),
        )
        if record is None:
            skipped += 1
            continue
        records.append(record)
    return records, skipped


def normalize_github(frame: pl.DataFrame) -> tuple[list[dict[str, object]], int]:
    """Normalize the GitHub seed snapshot."""
    records: list[dict[str, object]] = []
    skipped = 0
    for row in frame.iter_rows(named=True):
        display_name = row.get("display_name") or row.get("canonical_name")
        record = build_record(
            source="github",
            source_entity_id=str(row.get("canonical_name") or display_name or ""),
            raw_name=row.get("canonical_name") or display_name,
            display_name=display_name,
            aliases=[row.get("canonical_name") or "", row.get("display_name") or ""],
            description=row.get("description"),
            entity_type=row.get("type"),
            first_seen=coerce_date(row.get("first_seen")),
            popularity_score=float(row.get("total_stars") or 0),
        )
        if record is None:
            skipped += 1
            continue
        records.append(record)
    return records, skipped


def normalize_depsdev(frame: pl.DataFrame) -> tuple[list[dict[str, object]], int]:
    """Normalize the Deps.dev snapshot."""
    records: list[dict[str, object]] = []
    skipped = 0
    for row in frame.iter_rows(named=True):
        system = clean_label(row.get("system"))
        name = clean_label(row.get("name"))
        if not system or not name:
            skipped += 1
            continue
        record = build_record(
            source="depsdev",
            source_entity_id=f"{system}:{name}",
            raw_name=name,
            display_name=name,
            aliases=[name],
            description=row.get("description"),
            # Deps.dev does not expose a stable canonical type; keep this optional.
            entity_type=None,
            popularity_score=float(row.get("version_count") or 0),
        )
        if record is None:
            skipped += 1
            continue
        records.append(record)
    return records, skipped


def normalize_survey(frame: pl.DataFrame) -> tuple[list[dict[str, object]], int]:
    """Normalize the Stack Overflow survey snapshot."""
    records: list[dict[str, object]] = []
    skipped = 0
    for row in frame.iter_rows(named=True):
        technology = clean_label(row.get("technology"))
        if not technology:
            skipped += 1
            continue
        # The aggregated survey parquet can carry multiple count_* columns; treat them as signal,
        # but do not force a synthetic single category onto the entity.
        popularity = sum(
            int(value or 0)
            for column, value in row.items()
            if column.startswith("count_") and value not in (None, "")
        )
        survey_year = clean_label(row.get("survey_year"))
        survey_date = None
        if survey_year.isdigit():
            survey_date = date(int(survey_year), 1, 1)
        record = build_record(
            source="survey",
            source_entity_id=technology,
            raw_name=technology,
            display_name=technology,
            aliases=[technology],
            description=f"Stack Overflow survey signal for {technology}",
            entity_type=None,
            first_seen=survey_date,
            popularity_score=float(popularity),
        )
        if record is None:
            skipped += 1
            continue
        records.append(record)
    return records, skipped


def load_optional_parquet(path: Path) -> pl.DataFrame | None:
    """Load a parquet file if it exists."""
    if not path.exists():
        return None
    return pl.read_parquet(path)


def collect_source_frames() -> list[SourceFrame]:
    """Discover all source parquets that are present on disk."""
    candidates = [
        SourceFrame("curated", DATA_DIR / "curated_entities.parquet", None),
        SourceFrame("wikidata", DATA_DIR / "tech_entities_wikidata.parquet", None),
        SourceFrame("github", DATA_DIR / "technologies.parquet", None),
        SourceFrame("depsdev", DATA_DIR / "package_metadata.parquet", None),
        SourceFrame("survey", DATA_DIR / "survey_signals.parquet", None),
    ]
    frames: list[SourceFrame] = []
    for candidate in candidates:
        frame = load_optional_parquet(candidate.path)
        if frame is None:
            continue
        frames.append(SourceFrame(candidate.name, candidate.path, frame))
    return frames


def compute_snapshot_version(paths: list[Path]) -> str:
    """Compute a deterministic snapshot version from the source bytes."""
    digest = hashlib.sha256()
    for path in sorted(paths, key=lambda value: value.name):
        digest.update(path.name.encode("utf-8"))
        digest.update(path.read_bytes())
    return f"entity_snapshot_{digest.hexdigest()[:12]}"


def create_splink_predictions(records: list[dict[str, object]]) -> list[dict[str, object]]:
    """Run Splink deduplication and return pairwise predictions."""
    if len(records) < 2:
        return []

    frame = pl.DataFrame(records, schema_overrides={"first_seen": pl.Date})
    connection = duckdb.connect(database=":memory:")
    connection.register("entity_records", frame.to_arrow())

    settings = SettingsCreator(
        link_type="dedupe_only",
        unique_id_column_name="unique_id",
        probability_two_random_records_match=0.01,
        comparisons=[
            cl.ExactMatch("normalized_name"),
            cl.JaroWinklerAtThresholds("primary_name", [0.95, 0.9]),
        ],
        blocking_rules_to_generate_predictions=[
            block_on("normalized_name"),
            block_on("name_prefix_4"),
            block_on("name_variants", arrays_to_explode=["name_variants"]),
        ],
        additional_columns_to_retain=[
            "source",
            "source_entity_id",
            "primary_name",
            "normalized_name",
            "display_aliases",
            "name_variants",
            "description",
            "type",
            "first_seen",
            "popularity_score",
            "source_priority",
        ],
    )

    linker = Linker("entity_records", settings, DuckDBAPI(connection))
    max_pairs = max(1.0, min(1_000_000.0, float(len(records) * (len(records) - 1) // 2)))
    linker.training.estimate_u_using_random_sampling(max_pairs=max_pairs, seed=42)
    linker.training.estimate_probability_two_random_records_match(
        ["l.normalized_name = r.normalized_name"],
        recall=1.0,
    )
    linker.training.estimate_parameters_using_expectation_maximisation(block_on("name_prefix_4"))
    return linker.inference.predict().as_record_dict()


def best_variant_similarity(left_variants: list[str], right_variants: list[str]) -> tuple[float, str, str]:
    """Return the best RapidFuzz similarity across two variant sets."""
    left_candidates = left_variants or [""]
    right_candidates = right_variants or [""]
    best_score = 0.0
    best_left = ""
    best_right = ""
    for left in left_candidates:
        for right in right_candidates:
            score = float(fuzz.WRatio(left, right))
            if score > best_score:
                best_score = score
                best_left = left
                best_right = right
    return best_score, best_left, best_right


def should_merge_pair(pair: dict[str, object]) -> tuple[bool, str, float]:
    """Decide whether two records should be merged."""
    left_norm = clean_label(pair.get("normalized_name_l"))
    right_norm = clean_label(pair.get("normalized_name_r"))
    probability = float(pair.get("match_probability") or 0.0)
    left_variants = [
        clean_label(value)
        for value in (pair.get("name_variants_l") or [])
        if clean_label(value)
    ]
    right_variants = [
        clean_label(value)
        for value in (pair.get("name_variants_r") or [])
        if clean_label(value)
    ]
    rapidfuzz_score, _, _ = best_variant_similarity(left_variants, right_variants)

    # Short-name guard fires BEFORE the exact-normalized-match shortcut.
    # Two low-signal rows whose names normalize to "rx" (e.g. "GNU rx" vs an
    # alias "rx" of ReactiveX) were auto-merging on the exact-match gate,
    # inheriting each other's aliases.  For ≤3-char normalized names, require
    # strong evidence on BOTH probability and rapidfuzz similarity before
    # declaring a merge on name alone.
    short_name_thresh_prob = float(
        os.getenv("ENTITY_RESOLUTION_SHORT_NAME_PROBABILITY", "0.95")
    )
    short_name_thresh_score = float(
        os.getenv("ENTITY_RESOLUTION_SHORT_NAME_SCORE", "95")
    )
    if left_norm and right_norm and min(len(left_norm), len(right_norm)) <= 3:
        if probability < short_name_thresh_prob or rapidfuzz_score < short_name_thresh_score:
            return False, "short_name_guard", rapidfuzz_score

    if left_norm and left_norm == right_norm:
        return True, "normalized_match", 100.0

    strong_probability = float(os.getenv("ENTITY_RESOLUTION_STRONG_PROBABILITY", "0.85"))
    fuzzy_probability = float(os.getenv("ENTITY_RESOLUTION_FUZZY_PROBABILITY", "0.58"))
    fuzzy_score = float(os.getenv("ENTITY_RESOLUTION_FUZZY_SCORE", "92"))

    if probability >= strong_probability:
        return True, "high_probability", rapidfuzz_score
    if probability >= fuzzy_probability and rapidfuzz_score >= fuzzy_score:
        return True, "probability_and_similarity", rapidfuzz_score
    return False, "skip", rapidfuzz_score


def build_cluster_payloads(
    records: list[dict[str, object]],
    prediction_rows: list[dict[str, object]],
    snapshot_version: str,
) -> tuple[list[dict[str, object]], list[dict[str, object]], list[dict[str, object]]]:
    """Build snapshot, alias, and audit rows from the resolved clusters."""
    record_map = {record["unique_id"]: record for record in records}
    union_find = UnionFind(list(record_map))
    audit_rows: list[dict[str, object]] = []

    for pair in prediction_rows:
        should_merge, merge_reason, rapidfuzz_score = should_merge_pair(pair)
        audit_rows.append(
            {
                "left_record_id": pair.get("unique_id_l"),
                "right_record_id": pair.get("unique_id_r"),
                "left_source": pair.get("source_l"),
                "right_source": pair.get("source_r"),
                "match_probability": float(pair.get("match_probability") or 0.0),
                "match_weight": float(pair.get("match_weight") or 0.0),
                "rapidfuzz_score": rapidfuzz_score,
                "merge_decision": merge_reason if should_merge else "skip",
                "normalized_name_l": pair.get("normalized_name_l"),
                "normalized_name_r": pair.get("normalized_name_r"),
                "primary_name_l": pair.get("primary_name_l"),
                "primary_name_r": pair.get("primary_name_r"),
            }
        )
        if should_merge:
            union_find.union(str(pair.get("unique_id_l")), str(pair.get("unique_id_r")))

    clusters: dict[str, list[dict[str, object]]] = defaultdict(list)
    for record in records:
        clusters[union_find.find(record["unique_id"])].append(record)

    snapshot_rows: list[dict[str, object]] = []
    alias_rows: list[dict[str, object]] = []

    for cluster_records in clusters.values():
        display_name, primary_source = choose_cluster_display_label(cluster_records)
        canonical_name = slugify_name(display_name)
        alias_candidates = collect_cluster_aliases(cluster_records, canonical_name)
        source_records = sorted({str(record["unique_id"]) for record in cluster_records})
        sources = sorted({str(record["source"]) for record in cluster_records})
        type_value = choose_cluster_type(cluster_records)
        description = choose_cluster_description(cluster_records)
        first_seen = choose_cluster_first_seen(cluster_records)
        popularity_score = sum(float(record.get("popularity_score") or 0.0) for record in cluster_records)
        # URLs: prefer curated source, then wikidata, then any non-empty value.
        # Preference follows SOURCE_PRIORITY ordering (curated=0, wikidata=1, ...).
        homepage_url = ""
        repository_url = ""
        for record in sorted(cluster_records, key=lambda r: int(r.get("source_priority") or 999)):
            if not homepage_url and record.get("homepage_url"):
                homepage_url = str(record["homepage_url"])
            if not repository_url and record.get("repository_url"):
                repository_url = str(record["repository_url"])
            if homepage_url and repository_url:
                break
        entity_id = stable_entity_id(snapshot_version, source_records, canonical_name)
        match_support_count = sum(
            1
            for audit_row in audit_rows
            if audit_row["merge_decision"] != "skip"
            and (
                audit_row["left_record_id"] in source_records
                and audit_row["right_record_id"] in source_records
            )
        )
        merged_score = max(
            [1.0]
            + [float(row["match_probability"]) for row in audit_rows if row["merge_decision"] != "skip" and (row["left_record_id"] in source_records and row["right_record_id"] in source_records)]
        )

        snapshot_rows.append(
            {
                "entity_id": entity_id,
                "snapshot_version": snapshot_version,
                "canonical_name": canonical_name,
                "display_name": display_name,
                "description": description,
                "type": type_value,
                "first_seen": first_seen,
                "source_count": len(sources),
                "record_count": len(cluster_records),
                "alias_count": len(alias_candidates),
                "aliases": [row["alias"] for row in alias_candidates],
                "sources": sources,
                "source_records": source_records,
                "primary_source": primary_source,
                "match_support_count": match_support_count,
                "resolution_score": merged_score,
                "popularity_score": popularity_score,
                "homepage_url": homepage_url,
                "repository_url": repository_url,
            }
        )

        for alias_row in alias_candidates:
            alias_rows.append(
                {
                    "entity_id": entity_id,
                    "snapshot_version": snapshot_version,
                    "alias": alias_row["alias"],
                    "alias_normalized": alias_row["alias_normalized"],
                    "source": alias_row["source"],
                }
            )

    snapshot_rows.sort(key=lambda row: (row["canonical_name"], row["entity_id"]))
    alias_rows.sort(key=lambda row: (row["alias_normalized"], row["entity_id"]))
    audit_rows.sort(key=lambda row: (row["left_record_id"], row["right_record_id"]))
    return snapshot_rows, alias_rows, audit_rows


def choose_cluster_display_label(cluster_records: list[dict[str, object]]) -> tuple[str, str]:
    """Pick the best display label and its source for a cluster."""
    candidate_sources: dict[str, int] = {}
    candidate_labels: dict[str, list[str]] = defaultdict(list)

    for record in cluster_records:
        rank = source_rank(str(record["source"]))
        for label in record_label_candidates(record):
            normalized = normalize_for_similarity(label)
            if not normalized or is_placeholder_label(normalized) or is_generic_label(normalized):
                continue
            candidate_sources[normalized] = min(candidate_sources.get(normalized, rank), rank)
            candidate_labels[normalized].append(label)

    if not candidate_labels:
        fallback = clean_label(str(cluster_records[0].get("primary_name") or cluster_records[0].get("source_entity_id") or "entity"))
        return fallback, str(cluster_records[0].get("source") or "unknown")

    best_label = None
    best_source = "unknown"
    best_score = float("-inf")
    representatives = {
        normalized: choose_best_display_label(labels, "wikidata") or labels[0]
        for normalized, labels in candidate_labels.items()
    }

    for normalized, representative in representatives.items():
        similarity = 0.0
        comparisons = 0
        for other_normalized, other_representative in representatives.items():
            if other_normalized == normalized:
                continue
            similarity += float(fuzz.WRatio(normalize_for_similarity(representative), normalize_for_similarity(other_representative)))
            comparisons += 1
        mean_similarity = similarity / comparisons if comparisons else 100.0
        source_priority_bonus = (len(SOURCE_PRIORITY) - candidate_sources.get(normalized, len(SOURCE_PRIORITY))) * 1.5
        display_bonus = 0.0
        if representative in SPECIAL_DISPLAY_OVERRIDES.values():
            display_bonus += 3.0
        if any(char.isupper() for char in representative):
            display_bonus += 1.0
        if any(char in representative for char in ".-+#"):
            display_bonus += 1.5
        score = mean_similarity + source_priority_bonus + display_bonus - (0.05 * len(normalize_for_similarity(representative)))
        if score > best_score:
            best_label = representative
            best_source = source_name_from_rank(candidate_sources.get(normalized, len(SOURCE_PRIORITY)))
            best_score = score

    return best_label or clean_label(str(cluster_records[0].get("primary_name") or "entity")), best_source


def source_name_from_rank(rank: int) -> str:
    """Convert a source rank back into a source label."""
    for name, candidate_rank in SOURCE_PRIORITY.items():
        if candidate_rank == rank:
            return name
    return "unknown"


def choose_cluster_description(cluster_records: list[dict[str, object]]) -> str:
    """Pick the most useful description for a cluster."""
    best_description = ""
    best_score = float("-inf")
    for record in cluster_records:
        description = clean_label(str(record.get("description") or ""))
        if not description:
            continue
        source_bonus = (len(SOURCE_PRIORITY) - source_rank(str(record["source"]))) * 2.0
        score = len(description) + source_bonus
        if is_generic_label(description):
            score -= 5.0
        if score > best_score:
            best_description = description
            best_score = score
    return best_description


def choose_cluster_type(cluster_records: list[dict[str, object]]) -> str:
    """Pick a coarse type for a cluster."""
    type_counts = Counter(clean_label(str(record.get("type") or "")) for record in cluster_records if clean_label(str(record.get("type") or "")))
    if not type_counts:
        return ""

    top_type, top_count = type_counts.most_common(1)[0]
    tied = [kind for kind, count in type_counts.items() if count == top_count]
    if len(tied) == 1:
        return top_type

    tied_sources = {
        kind: min(
            source_rank(str(record["source"]))
            for record in cluster_records
            if clean_label(str(record.get("type") or "")) == kind
        )
        for kind in tied
    }
    return min(tied_sources, key=tied_sources.get)


def choose_cluster_first_seen(cluster_records: list[dict[str, object]]) -> date | None:
    """Return the earliest available first-seen date in a cluster."""
    seen_dates = [record.get("first_seen") for record in cluster_records if isinstance(record.get("first_seen"), date)]
    if not seen_dates:
        return None
    return min(seen_dates)


def collect_cluster_aliases(cluster_records: list[dict[str, object]], canonical_name: str) -> list[dict[str, object]]:
    """Build a deduplicated alias payload for one entity cluster."""
    alias_candidates: dict[str, dict[str, object]] = {}
    canonical_normalized = normalize_for_similarity(canonical_name)

    for record in cluster_records:
        record_source = str(record["source"])
        for label in record_label_candidates(record):
            normalized = normalize_for_similarity(label)
            if not normalized or normalized == canonical_normalized:
                continue
            if is_placeholder_label(normalized) or is_generic_label(normalized):
                continue
            score = candidate_display_score(label, record_source)
            current = alias_candidates.get(normalized)
            if current is None or score > float(current["score"]):
                alias_candidates[normalized] = {
                    "alias": label,
                    "alias_normalized": normalized,
                    "source": record_source,
                    "score": score,
                }

    aliases = sorted(alias_candidates.values(), key=lambda item: (item["alias_normalized"], item["alias"]))
    return aliases


# Canonical name → slug ID for entities that are seeded in entity-catalog migrations.
# These ensure the pipeline reuses the same slug IDs rather than generating new uuid5s,
# which would create duplicate rows in the technology table.
SEEDED_ENTITY_IDS: dict[str, str] = {
    "java": "java",
    "python": "python",
    "postgresql": "postgresql",
    "postgres": "postgresql",
    "redis": "redis",
    "kubernetes": "kubernetes",
    "k8s": "kubernetes",
    "react": "react",
    "apache-kafka": "kafka",
    "kafka": "kafka",
    "terraform": "terraform",
    "spring-boot": "spring-boot",
    "apache-airflow": "airflow",
    "airflow": "airflow",
    # Additional well-known entities with stable IDs
    "docker": "docker",
    # Moby is Docker's open-source upstream; keep as a separate entity, not merged into docker
    "moby": "moby",
    "nginx": "nginx",
    "go": "go",
    "rust": "rust",
    "typescript": "typescript",
    "javascript": "javascript",
    "node-js": "nodejs",
    "nodejs": "nodejs",
    "elasticsearch": "elasticsearch",
    "git": "git",
    "ansible": "ansible",
    "helm": "helm",
    "prometheus": "prometheus",
    "grafana": "grafana",
    "mongodb": "mongodb",
    "mysql": "mysql",
    "sqlite": "sqlite",
    "vue": "vue",
    "angular": "angular",
    "next-js": "nextjs",
    "nextjs": "nextjs",
    "flask": "flask",
    "django": "django",
    "fastapi": "fastapi",
    "pytorch": "pytorch",
    "tensorflow": "tensorflow",
    "linux": "linux",
}


def stable_entity_id(snapshot_version: str, source_records: list[str], canonical_name: str = "") -> str:
    """Build a deterministic entity UUID from a snapshot and cluster members.

    If the canonical_name matches a seeded entity, return the pre-assigned slug ID
    so the pipeline reuses the same row as the entity-catalog seed migration.
    """
    if canonical_name and canonical_name in SEEDED_ENTITY_IDS:
        return SEEDED_ENTITY_IDS[canonical_name]
    seed = f"{snapshot_version}::{'|'.join(sorted(source_records))}"
    return str(uuid.uuid5(uuid.NAMESPACE_URL, seed))


def write_parquet(
    rows: list[dict[str, object]],
    path: Path,
    *,
    schema_overrides: dict[str, pl.DataType] | None = None,
) -> None:
    """Write rows to parquet if there is data."""
    path.parent.mkdir(parents=True, exist_ok=True)
    if not rows:
        pl.DataFrame().write_parquet(path)
        return
    pl.DataFrame(rows, schema_overrides=schema_overrides or {}).write_parquet(path)


def print_summary(
    *,
    source_stats: dict[str, dict[str, int]],
    snapshot_rows: list[dict[str, object]],
    alias_rows: list[dict[str, object]],
    audit_rows: list[dict[str, object]],
    snapshot_version: str,
) -> None:
    """Emit a concise run summary."""
    print(f"Entity resolution snapshot: {snapshot_version}")
    for source, stats in source_stats.items():
        print(
            f"  {source}: {stats['input_rows']} input rows, {stats['normalized_rows']} normalized rows, {stats['skipped_rows']} skipped"
        )
    print(f"  clusters: {len(snapshot_rows)}")
    print(f"  aliases: {len(alias_rows)}")
    print(f"  matched pairs: {sum(1 for row in audit_rows if row['merge_decision'] != 'skip')}")
    top_entities = sorted(snapshot_rows, key=lambda row: (row["record_count"], row["source_count"]), reverse=True)[:10]
    if top_entities:
        print("\nTop resolved entities:")
        for entity in top_entities:
            print(
                f"  - {entity['display_name']} ({entity['canonical_name']}): "
                f"{entity['record_count']} records, {entity['source_count']} sources, {entity['alias_count']} aliases"
            )


def main() -> int:
    """Run the entity resolution pipeline."""
    source_frames = collect_source_frames()
    if not source_frames:
        print("ERROR: No source parquet files were found in data/", file=sys.stderr)
        return 1

    snapshot_version = compute_snapshot_version([frame.path for frame in source_frames])
    source_stats: dict[str, dict[str, int]] = {}
    normalized_records: list[dict[str, object]] = []

    for source_frame in source_frames:
        if source_frame.name == "curated":
            records, skipped = normalize_curated(source_frame.frame)
        elif source_frame.name == "wikidata":
            records, skipped = normalize_wikidata(source_frame.frame)
        elif source_frame.name == "github":
            records, skipped = normalize_github(source_frame.frame)
        elif source_frame.name == "depsdev":
            records, skipped = normalize_depsdev(source_frame.frame)
        elif source_frame.name == "survey":
            records, skipped = normalize_survey(source_frame.frame)
        else:
            records, skipped = [], 0

        source_stats[source_frame.name] = {
            "input_rows": source_frame.frame.height,
            "normalized_rows": len(records),
            "skipped_rows": skipped,
        }
        normalized_records.extend(records)

    if not normalized_records:
        print("ERROR: No usable technology rows were found across the available sources.", file=sys.stderr)
        return 1

    predictions = create_splink_predictions(normalized_records)
    snapshot_rows, alias_rows, audit_rows = build_cluster_payloads(normalized_records, predictions, snapshot_version)

    write_parquet(snapshot_rows, DEFAULT_SNAPSHOT_PATH, schema_overrides={"first_seen": pl.Date})
    write_parquet(alias_rows, DEFAULT_ALIAS_PATH)
    write_parquet(audit_rows, DEFAULT_AUDIT_PATH)

    print_summary(
        source_stats=source_stats,
        snapshot_rows=snapshot_rows,
        alias_rows=alias_rows,
        audit_rows=audit_rows,
        snapshot_version=snapshot_version,
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
"""Populate alias-enrichment columns using catalog and source-derived evidence.

This step classifies only aliases still in their default state:
  - ``alias_kind='unknown'``
  - ``review_status='unreviewed'``
  - ``source IS NULL`` or ``source='catalog_bootstrap'``

Everything else is preserved unless ``--force`` is passed.

Supported evidence, in order:
  1. canonical name / entity id
  2. package registry metadata (opt-in via ``--query-registries``)
  3. repository URL repo-name match
  4. homepage / docs URL path segment match
  5. structural acronym backed by another alias or canonical name
  6. too-short suppression (<= 2 chars)
  7. otherwise mark ``needs_review``
"""

from __future__ import annotations

import argparse
import json
import os
import re
import time

from wordfreq import zipf_frequency

# Catalog-observable common-word detection. Zipf frequency ≥ 5.0 corresponds
# to "very common English word" per wordfreq's scale (5.0 ≈ once per 100k
# words, 6.0 ≈ once per 10k, 7.0 ≈ once per 1k). Aliases that are common
# English words AND single-token AND short cannot be disambiguated reliably
# from prose, so they're tagged alias_kind='common_word' for the
# MentionClassifier to penalize heavily.
COMMON_WORD_ZIPF_THRESHOLD = 4.5
COMMON_WORD_MAX_LENGTH = 8
from dataclasses import dataclass
from pathlib import Path
from typing import Any
from urllib.parse import quote, unquote, urlparse

import requests

DEFAULT_DB_URL = os.getenv(
    "DATABASE_URL", "postgresql://techpulse:techpulse@localhost:5432/techpulse"
)
DEFAULT_BATCH_SIZE = 500
DEFAULT_EDITABLE_SOURCES = {"", "catalog_bootstrap"}
AUTO_SOURCES = {
    "catalog_canonical",
    "catalog_canonical_short_no_proof",
    "npm",
    "pypi",
    "crates",
    "github_repo",
    "docs_url",
    "structural_acronym",
    "too_short",
    "wordfreq_common_word",
}
# Canonical-name aliases at or below this length that lack ANY catalog-observable
# proof signal (registry, repo, URL, acronym) are demoted to title_heading_only.
# This stops canonicals like "With" / "Open" / "Long" / "COM" / "BALL" from
# matching arbitrary prose. Longer canonicals remain body_allowed because the
# probability of a common-English collision drops sharply past 4 characters.
SHORT_CANONICAL_MAX_LENGTH = 4


@dataclass(frozen=True)
class AliasRow:
    id: int
    entity_id: str
    alias_text: str
    canonical_name: str
    homepage_url: str
    repository_url: str
    documentation_url: str
    description: str
    match_policy: str
    alias_kind: str
    surfaceable: bool
    ambiguity_score: float
    source: str | None
    review_status: str


@dataclass(frozen=True)
class Classification:
    bucket: str
    alias_kind: str | None = None
    match_policy: str | None = None
    surfaceable: bool | None = None
    source: str | None = None
    review_status: str | None = None


@dataclass(frozen=True)
class EntityFeatureRow:
    entity_id: str
    canonical_name: str
    name: str
    source: str
    category_id: str
    current_entity_type: str
    alias_kinds: frozenset[str]


@dataclass(frozen=True)
class EntityFeatureUpdate:
    entity_id: str
    entity_type: str
    tech_relevance_score: float


def _env_bool(name: str, default: bool = False) -> bool:
    raw = os.getenv(name)
    if raw is None:
        return default
    return raw.strip().lower() in {"1", "true", "yes", "on"}


def _resolve_cache_path(cache_path: str) -> Path:
    path = Path(cache_path)
    cache_root = os.getenv("TECHPULSE_CACHE_ROOT")
    if not cache_root:
        return path
    if path.is_absolute():
        return path
    return Path(cache_root).expanduser() / path


def column_exists(conn, table_name: str, column_name: str) -> bool:
    # Tests pass a bare object() as conn. In that case the column cannot be
    # inspected; fall back to False so the caller takes the "column absent"
    # branch (matches pre-wave-1A behavior).
    if not hasattr(conn, "cursor"):
        return False
    with conn.cursor() as cur:
        cur.execute(
            """
            SELECT 1
            FROM information_schema.columns
            WHERE table_name = %s
              AND column_name = %s
            """,
            (table_name, column_name),
        )
        return cur.fetchone() is not None


def load_alias_rows(conn) -> list[AliasRow]:
    has_canonical_name = column_exists(conn, "technology", "canonical_name")
    has_homepage_url = column_exists(conn, "technology", "homepage_url")
    has_repository_url = column_exists(conn, "technology", "repository_url")
    has_description = column_exists(conn, "technology", "description")
    has_docs_url = column_exists(conn, "technology", "documentation_url")

    canonical_expr = (
        "COALESCE(NULLIF(t.canonical_name, ''), t.name)"
        if has_canonical_name
        else "t.name"
    )
    homepage_expr = "COALESCE(t.homepage_url, '')" if has_homepage_url else "''"
    repository_expr = "COALESCE(t.repository_url, '')" if has_repository_url else "''"
    docs_expr = "COALESCE(t.documentation_url, '')" if has_docs_url else "''"
    description_expr = "COALESCE(t.description, '')" if has_description else "''"

    sql = f"""
        SELECT
            a.id,
            a.tech_id,
            a.alias,
            {canonical_expr} AS canonical_name,
            {homepage_expr} AS homepage_url,
            {repository_expr} AS repository_url,
            {docs_expr} AS documentation_url,
            {description_expr} AS description,
            COALESCE(a.match_policy, 'body_allowed') AS match_policy,
            COALESCE(a.alias_kind, 'unknown') AS alias_kind,
            COALESCE(a.surfaceable, TRUE) AS surfaceable,
            COALESCE(a.ambiguity_score, 0.0) AS ambiguity_score,
            a.source,
            COALESCE(a.review_status, 'unreviewed') AS review_status
        FROM technology_alias a
        JOIN technology t ON t.id = a.tech_id
        ORDER BY a.tech_id, a.alias, a.id
    """

    with conn.cursor() as cur:
        cur.execute(sql)
        rows = cur.fetchall()

    return [
        AliasRow(
            id=row[0],
            entity_id=row[1],
            alias_text=row[2] or "",
            canonical_name=row[3] or "",
            homepage_url=row[4] or "",
            repository_url=row[5] or "",
            documentation_url=row[6] or "",
            description=row[7] or "",
            match_policy=row[8] or "body_allowed",
            alias_kind=row[9] or "unknown",
            surfaceable=bool(row[10]),
            ambiguity_score=float(row[11] or 0.0),
            source=row[12],
            review_status=row[13] or "unreviewed",
        )
        for row in rows
    ]


def _curated_seed_dir() -> Path:
    return Path(
        os.getenv("TECHPULSE_SEEDS_DIR")
        or (Path(__file__).resolve().parents[2] / "data" / "seeds")
    )


def _slugify_canonical_name(text: str | None) -> str:
    value = str(text or "").strip().lower()
    value = value.replace("&", " and ")
    value = value.replace("+", " plus ")
    value = value.replace("#", " sharp ")
    value = value.replace("/", " ")
    value = value.replace(".", " ")
    value = value.replace("_", " ")
    value = value.replace("-", " ")
    value = re.sub(r"[^a-z0-9]+", " ", value)
    return " ".join(value.split()).replace(" ", "-")


def load_curated_entity_types() -> dict[str, str]:
    """Return seed entity_type values keyed by canonical slug and lower name."""
    try:
        import yaml
    except ImportError:
        return {}

    seed_path = _curated_seed_dir() / "curated_technologies.yaml"
    if not seed_path.exists():
        return {}
    try:
        doc = yaml.safe_load(seed_path.read_text()) or {}
    except Exception:
        return {}

    out: dict[str, str] = {}
    for entry in doc.get("technologies") or []:
        canonical = (entry.get("canonical_name") or "").strip()
        entity_type = (entry.get("entity_type") or "").strip()
        if not canonical or not entity_type:
            continue
        out[canonical.lower()] = entity_type
        out[_slugify_canonical_name(canonical)] = entity_type
    return out


def load_entity_feature_rows(conn) -> list[EntityFeatureRow]:
    has_entity_type = column_exists(conn, "technology", "entity_type")
    has_relevance = column_exists(conn, "technology", "tech_relevance_score")
    if not has_entity_type or not has_relevance:
        return []

    has_canonical_name = column_exists(conn, "technology", "canonical_name")
    has_source = column_exists(conn, "technology", "source")
    canonical_expr = (
        "COALESCE(NULLIF(t.canonical_name, ''), t.name)"
        if has_canonical_name
        else "t.name"
    )
    source_expr = "COALESCE(t.source, '')" if has_source else "''"

    with conn.cursor() as cur:
        cur.execute(
            f"""
            SELECT
                t.id,
                {canonical_expr} AS canonical_name,
                t.name,
                {source_expr} AS source,
                COALESCE(t.category_id, '') AS category_id,
                COALESCE(t.entity_type, 'unknown') AS entity_type,
                COALESCE(
                    array_agg(DISTINCT a.alias_kind)
                        FILTER (WHERE a.alias_kind IS NOT NULL),
                    ARRAY[]::text[]
                ) AS alias_kinds
            FROM technology t
            LEFT JOIN technology_alias a ON a.tech_id = t.id
            GROUP BY t.id, t.name, t.category_id, t.entity_type, {canonical_expr}, {source_expr}
            ORDER BY t.id
            """
        )
        rows = cur.fetchall()

    return [
        EntityFeatureRow(
            entity_id=row[0],
            canonical_name=row[1] or "",
            name=row[2] or "",
            source=row[3] or "",
            category_id=row[4] or "",
            current_entity_type=row[5] or "unknown",
            alias_kinds=frozenset(kind for kind in (row[6] or []) if kind),
        )
        for row in rows
    ]


def derive_entity_features(
    row: EntityFeatureRow, curated_entity_types: dict[str, str]
) -> EntityFeatureUpdate:
    alias_kinds = row.alias_kinds
    source = row.source.strip().lower()
    current_type = row.current_entity_type.strip().lower()
    category_id = row.category_id.strip().lower()
    curated_type = (
        curated_entity_types.get(row.entity_id)
        or curated_entity_types.get(row.canonical_name.strip().lower())
        or curated_entity_types.get(row.name.strip().lower())
        or curated_entity_types.get(_slugify_canonical_name(row.canonical_name))
        or curated_entity_types.get(_slugify_canonical_name(row.name))
    )

    if "package" in alias_kinds:
        entity_type = "library"
    elif "repo" in alias_kinds and not (alias_kinds & {"package", "url_fragment", "acronym"}):
        entity_type = "tool"
    elif current_type == "programming_language" or category_id == "languages":
        entity_type = "programming_language"
    elif current_type == "framework":
        entity_type = "framework"
    elif source == "curated_bootstrap" and curated_type:
        entity_type = curated_type
    else:
        entity_type = "unknown"

    if source == "curated_bootstrap":
        relevance = 0.85
    elif "package" in alias_kinds:
        relevance = 0.75
    elif "repo" in alias_kinds:
        relevance = 0.65
    else:
        relevance = 0.5

    return EntityFeatureUpdate(row.entity_id, entity_type, relevance)


def apply_entity_feature_updates(
    conn, *, updates: list[EntityFeatureUpdate], batch_size: int
) -> int:
    from psycopg2.extras import execute_values

    updated = 0
    for start in range(0, len(updates), batch_size):
        chunk = updates[start : start + batch_size]
        if not chunk:
            continue
        with conn.cursor() as cur:
            execute_values(
                cur,
                """
                UPDATE technology AS t
                SET entity_type = data.entity_type,
                    tech_relevance_score = data.tech_relevance_score
                FROM (VALUES %s) AS data
                    (id, entity_type, tech_relevance_score)
                WHERE t.id = data.id
                """,
                [
                    (update.entity_id, update.entity_type, update.tech_relevance_score)
                    for update in chunk
                ],
            )
        updated += len(chunk)
    if updated:
        conn.commit()
    return updated


def _normalize_text(value: str) -> str:
    return value.strip()


def _normalize_url(url: str) -> str:
    if not url:
        return ""
    raw = url.strip()
    if not raw:
        return ""

    if raw.startswith("git+"):
        raw = raw[4:]
    if raw.startswith("git@github.com:"):
        raw = "https://github.com/" + raw[len("git@github.com:") :]
    elif raw.startswith("ssh://git@github.com/"):
        raw = "https://github.com/" + raw[len("ssh://git@github.com/") :]
    elif raw.startswith("github.com/"):
        raw = "https://" + raw

    parsed = urlparse(raw)
    if not parsed.scheme or not parsed.netloc:
        return ""

    scheme = parsed.scheme.lower()
    netloc = parsed.netloc.lower()
    path = re.sub(r"/+", "/", parsed.path or "").rstrip("/")
    if path.endswith(".git"):
        path = path[:-4]
    return f"{scheme}://{netloc}{path}"


def _path_segments(url: str) -> set[str]:
    parsed = urlparse(url.strip())
    return {
        unquote(segment).strip().lower()
        for segment in parsed.path.split("/")
        if segment.strip()
    }


def _github_repo_slug(url: str) -> tuple[str, str] | None:
    normalized = _normalize_url(url)
    if not normalized:
        return None
    parsed = urlparse(normalized)
    if parsed.netloc not in {"github.com", "www.github.com"}:
        return None
    parts = [part for part in parsed.path.split("/") if part]
    if len(parts) < 2:
        return None
    return parts[0], parts[1]


def _token_initials(text: str) -> str:
    tokens = re.findall(r"[A-Za-z0-9]+", text)
    return "".join(token[0].upper() for token in tokens if token)


def _is_structural_acronym(alias_text: str, candidate_phrases: list[str]) -> bool:
    alias = alias_text.strip()
    if not alias or alias.upper() != alias or len(alias) > 6:
        return False
    for phrase in candidate_phrases:
        phrase = phrase.strip()
        if not phrase or phrase.lower() == alias.lower():
            continue
        if _token_initials(phrase) == alias:
            return True
    return False


def _editable_source(source: str | None) -> bool:
    return (source or "") in DEFAULT_EDITABLE_SOURCES


def _manual_source(source: str | None) -> bool:
    normalized = (source or "").strip()
    if not normalized:
        return False
    return normalized not in DEFAULT_EDITABLE_SOURCES and normalized not in AUTO_SOURCES


def _entity_url_set(row: AliasRow) -> set[str]:
    return {
        normalized
        for normalized in {
            _normalize_url(row.homepage_url),
            _normalize_url(row.repository_url),
            _normalize_url(row.documentation_url),
        }
        if normalized
    }


def _extract_npm_urls(payload: dict[str, Any], alias_text: str) -> set[str]:
    urls: set[str] = {
        _normalize_url(f"https://www.npmjs.com/package/{alias_text}"),
    }

    def add_candidate(candidate: Any) -> None:
        if isinstance(candidate, str):
            normalized = _normalize_url(candidate)
            if normalized:
                urls.add(normalized)
        elif isinstance(candidate, dict):
            for key in ("url", "web", "homepage"):
                value = candidate.get(key)
                if isinstance(value, str):
                    normalized = _normalize_url(value)
                    if normalized:
                        urls.add(normalized)

    add_candidate(payload.get("homepage"))
    add_candidate(payload.get("repository"))
    add_candidate(payload.get("bugs"))

    latest = payload.get("dist-tags", {}).get("latest")
    if latest:
        version_payload = payload.get("versions", {}).get(latest, {})
        add_candidate(version_payload.get("homepage"))
        add_candidate(version_payload.get("repository"))
        add_candidate(version_payload.get("bugs"))
    return urls


def _extract_pypi_urls(payload: dict[str, Any], alias_text: str) -> set[str]:
    info = payload.get("info", {})
    urls: set[str] = {
        _normalize_url(f"https://pypi.org/project/{alias_text}/"),
    }
    for key in ("home_page", "project_url", "docs_url"):
        normalized = _normalize_url(info.get(key) or "")
        if normalized:
            urls.add(normalized)
    for value in (info.get("project_urls") or {}).values():
        normalized = _normalize_url(value or "")
        if normalized:
            urls.add(normalized)
    return urls


def _extract_crates_urls(payload: dict[str, Any], alias_text: str) -> set[str]:
    crate = payload.get("crate", {})
    urls: set[str] = {
        _normalize_url(f"https://crates.io/crates/{alias_text}"),
    }
    for key in ("homepage", "repository", "documentation"):
        normalized = _normalize_url(crate.get(key) or "")
        if normalized:
            urls.add(normalized)
    return urls


class RegistryClient:
    def __init__(
        self,
        *,
        enabled: bool,
        session: requests.Session | None = None,
        cache_path: Path | None = None,
    ):
        self.enabled = enabled
        self.session = session or requests.Session()
        self.cache_path = cache_path or _resolve_cache_path(
            "alias_enrichment/registry_cache.json"
        )
        self.api_calls = 0
        self.cached = 0
        self._dirty = False
        self._cache: dict[str, dict[str, Any]] = self._load_cache()

    def _load_cache(self) -> dict[str, dict[str, Any]]:
        if not self.cache_path.exists():
            return {}
        try:
            return json.loads(self.cache_path.read_text())
        except (json.JSONDecodeError, OSError):
            return {}

    def save(self) -> None:
        if not self.enabled or not self._dirty:
            return
        self.cache_path.parent.mkdir(parents=True, exist_ok=True)
        self.cache_path.write_text(json.dumps(self._cache, indent=2, sort_keys=True))
        self._dirty = False

    def _request_json(self, registry: str, alias_text: str) -> dict[str, Any]:
        key = f"{registry}:{alias_text}"
        if key in self._cache:
            self.cached += 1
            return self._cache[key]

        encoded = quote(alias_text, safe="")
        if registry == "npm":
            url = f"https://registry.npmjs.org/{encoded}"
        elif registry == "pypi":
            url = f"https://pypi.org/pypi/{encoded}/json"
        elif registry == "crates":
            url = f"https://crates.io/api/v1/crates/{encoded}"
        else:
            raise ValueError(f"Unknown registry {registry!r}")

        try:
            response = self.session.get(url, timeout=15)
            self.api_calls += 1
            if response.status_code == 404:
                payload = {"found": False, "urls": []}
            else:
                response.raise_for_status()
                data = response.json()
                if registry == "npm":
                    urls = sorted(_extract_npm_urls(data, alias_text))
                elif registry == "pypi":
                    urls = sorted(_extract_pypi_urls(data, alias_text))
                else:
                    urls = sorted(_extract_crates_urls(data, alias_text))
                payload = {"found": True, "urls": urls}
        except requests.RequestException:
            payload = {"found": False, "urls": []}

        self._cache[key] = payload
        self._dirty = True
        return payload

    def match_package_source(self, alias_text: str, entity_urls: set[str]) -> str | None:
        if not self.enabled or not entity_urls:
            return None
        for registry in ("npm", "pypi", "crates"):
            payload = self._request_json(registry, alias_text)
            if not payload.get("found"):
                continue
            registry_urls = {
                normalized
                for normalized in (_normalize_url(url) for url in payload.get("urls", []))
                if normalized
            }
            if entity_urls & registry_urls:
                return registry
        return None


def _is_english_common_word(alias_text: str) -> bool:
    """Return True when the alias looks like ordinary English prose.

    Catalog-observable: uses wordfreq's Zipf frequency scale (already a
    pipeline dep for resolve_entities). Multi-token aliases (spaces,
    punctuation) are never flagged — "React Native" stays a tech term
    even though "native" has high Zipf. Only single-token, short,
    all-alpha aliases can be common_word.
    """
    if not alias_text:
        return False
    if any(ch in alias_text for ch in (" ", "-", ".", "/", "_")):
        return False
    if len(alias_text) > COMMON_WORD_MAX_LENGTH:
        return False
    if not alias_text.replace("'", "").isalpha():
        return False
    try:
        zipf = zipf_frequency(alias_text.lower(), "en")
    except Exception:  # noqa: BLE001
        return False
    return zipf >= COMMON_WORD_ZIPF_THRESHOLD


def classify_alias(
    row: AliasRow,
    *,
    sibling_texts: list[str],
    registry_client: RegistryClient,
) -> Classification:
    alias_text = _normalize_text(row.alias_text)
    alias_lower = alias_text.lower()
    canonical_lower = _normalize_text(row.canonical_name).lower()

    is_canonical_alias = alias_lower and (
        alias_lower == canonical_lower or alias_text == row.entity_id
    )

    entity_urls = _entity_url_set(row)
    registry_source = registry_client.match_package_source(alias_text, entity_urls)
    if registry_source:
        return Classification(
            bucket="package",
            alias_kind="package",
            match_policy="body_allowed",
            surfaceable=True,
            source=registry_source,
            review_status="auto_enriched",
        )

    # Common English words — catalog-observable via wordfreq. Run AFTER
    # registry_source so a legit package like "node" (whose canonical-name
    # alias is flagged by wordfreq as a common word) still wins on the
    # strongest proof. Run BEFORE repo / url_fragment so a generic repo
    # named "get" or "make" can't rescue the alias.
    if _is_english_common_word(alias_text):
        # Short common words (<=4 chars) are hopeless — title/heading only.
        # Longer common words are body_allowed but tagged so the
        # MentionClassifier can penalize body-only matches.
        policy = "title_heading_only" if len(alias_text) <= 4 else "body_allowed"
        return Classification(
            bucket="common_word",
            alias_kind="common_word",
            match_policy=policy,
            surfaceable=True,
            source="wordfreq_common_word",
            review_status="auto_enriched",
        )

    is_short_canonical = is_canonical_alias and len(alias_text) <= SHORT_CANONICAL_MAX_LENGTH

    # URL fragment and repo-slug proofs are weak when the alias is a short
    # canonical: any repo named "make" on github, or any path segment like
    # "/software/make/", rescues the entity even when the catalog string
    # is itself a common English word. For SHORT CANONICAL aliases we
    # therefore require a stronger proof (package registry or structural
    # acronym). Long aliases and non-canonical aliases keep url_fragment /
    # repo as sufficient proof, unchanged from pre-PR behavior.
    if not is_short_canonical:
        repo_slug = _github_repo_slug(row.repository_url)
        if repo_slug and alias_lower == repo_slug[1].lower():
            return Classification(
                bucket="repo",
                alias_kind="repo",
                match_policy="body_allowed",
                surfaceable=True,
                source="github_repo",
                review_status="auto_enriched",
            )

        for url in (row.homepage_url, row.documentation_url):
            if alias_lower and alias_lower in _path_segments(url):
                return Classification(
                    bucket="url_fragment",
                    alias_kind="url_fragment",
                    match_policy="body_allowed",
                    surfaceable=True,
                    source="docs_url",
                    review_status="auto_enriched",
                )

    if _is_structural_acronym(alias_text, sibling_texts):
        return Classification(
            bucket="acronym",
            alias_kind="acronym",
            match_policy="body_allowed",
            surfaceable=True,
            source="structural_acronym",
            review_status="auto_enriched",
        )

    if is_canonical_alias:
        # Canonical-name alias with NO proof signal (no package registry
        # hit, no repo slug match, no URL fragment, no structural acronym).
        # Short canonicals here are the "Make / With / Open / Long / COM /
        # BALL" class — they should only match when the user has
        # explicitly named them in a title or heading, not when the word
        # merely appears in prose. Longer canonicals (>4 chars) remain
        # body_allowed on the assumption that common-English collisions
        # tail off quickly with length.
        if len(alias_text) <= SHORT_CANONICAL_MAX_LENGTH:
            return Classification(
                bucket="canonical",
                alias_kind="canonical",
                match_policy="title_heading_only",
                surfaceable=True,
                source="catalog_canonical_short_no_proof",
                review_status="auto_enriched",
            )
        return Classification(
            bucket="canonical",
            alias_kind="canonical",
            match_policy="body_allowed",
            surfaceable=True,
            source="catalog_canonical",
            review_status="auto_enriched",
        )

    if len(alias_text) <= 2:
        return Classification(
            bucket="too_short",
            alias_kind="unknown",
            match_policy="never_surface",
            surfaceable=False,
            source="too_short",
            review_status="auto_enriched",
        )

    return Classification(bucket="needs_review", review_status="needs_review")


def apply_classification_updates(
    conn,
    *,
    classified_updates: list[tuple[int, str, str, bool, str, str]],
    review_updates: list[tuple[int, str]],
    batch_size: int,
) -> int:
    from psycopg2.extras import execute_values

    updated = 0

    for start in range(0, len(classified_updates), batch_size):
        chunk = classified_updates[start : start + batch_size]
        if not chunk:
            continue
        with conn.cursor() as cur:
            execute_values(
                cur,
                """
                UPDATE technology_alias AS ta
                SET alias_kind = data.alias_kind,
                    match_policy = data.match_policy,
                    surfaceable = data.surfaceable,
                    source = data.source,
                    review_status = data.review_status
                FROM (VALUES %s) AS data
                    (id, alias_kind, match_policy, surfaceable, source, review_status)
                WHERE ta.id = data.id
                """,
                chunk,
            )
        updated += len(chunk)

    for start in range(0, len(review_updates), batch_size):
        chunk = review_updates[start : start + batch_size]
        if not chunk:
            continue
        with conn.cursor() as cur:
            execute_values(
                cur,
                """
                UPDATE technology_alias AS ta
                SET review_status = data.review_status
                FROM (VALUES %s) AS data (id, review_status)
                WHERE ta.id = data.id
                """,
                chunk,
            )
        updated += len(chunk)

    if updated:
        conn.commit()
    return updated


def _print_summary(
    *,
    scanned: int,
    classified_counts: dict[str, int],
    needs_review: int,
    manual_skipped: int,
    registry_client: RegistryClient,
    runtime_seconds: float,
) -> None:
    classified_total = sum(classified_counts.values())
    print("Alias enrichment summary")
    print(f"  Scanned:        {scanned}")
    print(
        "  Classified:     "
        f"{classified_total} "
        "("
        f"canonical={classified_counts['canonical']} "
        f"package={classified_counts['package']} "
        f"repo={classified_counts['repo']} "
        f"url_fragment={classified_counts['url_fragment']} "
        f"acronym={classified_counts['acronym']} "
        f"too_short={classified_counts['too_short']}"
        ")"
    )
    print(f"  Needs review:   {needs_review}")
    print(f"  Manually tagged (skipped): {manual_skipped}")
    print(
        "  Registry API calls: "
        f"{registry_client.api_calls} (cached {registry_client.cached})"
    )
    print(f"  Runtime:        {runtime_seconds:.1f}s")


def run(
    conn,
    *,
    dry_run: bool,
    query_registries: bool,
    batch_size: int,
    force: bool = False,
    reclassify_auto: bool = False,
    registry_client: RegistryClient | None = None,
) -> dict[str, Any]:
    started_at = time.monotonic()
    rows = load_alias_rows(conn)
    registry_client = registry_client or RegistryClient(enabled=query_registries)

    sibling_texts_by_entity: dict[str, list[str]] = {}
    for row in rows:
        sibling_texts_by_entity.setdefault(row.entity_id, []).append(row.alias_text)
        if row.canonical_name:
            sibling_texts_by_entity[row.entity_id].append(row.canonical_name)

    classified_counts = {
        "canonical": 0,
        "package": 0,
        "repo": 0,
        "url_fragment": 0,
        "acronym": 0,
        "too_short": 0,
        "common_word": 0,
    }
    manual_skipped = 0
    classified_updates: list[tuple[int, str, str, bool, str, str]] = []
    review_updates: list[tuple[int, str]] = []

    for row in rows:
        # Manually-curated rows are ALWAYS skipped unless --force is set.
        # This protects hand-edits from being overwritten by auto-
        # classification on every run or by a --reclassify-auto sweep.
        if not force and _manual_source(row.source):
            manual_skipped += 1
            continue

        # Skip logic for pipeline-authored + default rows:
        #   - force=True: re-classify everything (including manual edits above)
        #   - reclassify_auto=True: re-classify pipeline-authored rows
        #     (source in AUTO_SOURCES) even when alias_kind/review_status are
        #     already set. Used after shipping new proof-signal logic so the
        #     updated rules actually reach already-enriched rows.
        #   - Default: only process rows that look untouched (alias_kind=
        #     'unknown', review_status='unreviewed', editable source).
        if not force:
            is_auto_row = (row.source or "").lower() in AUTO_SOURCES
            processable = _editable_source(row.source) or (reclassify_auto and is_auto_row)
            untouched_metadata = (
                row.alias_kind == "unknown" and row.review_status == "unreviewed"
            )
            if not processable:
                continue
            if not untouched_metadata and not (reclassify_auto and is_auto_row):
                continue

        classification = classify_alias(
            row,
            sibling_texts=sibling_texts_by_entity.get(row.entity_id, []),
            registry_client=registry_client,
        )
        if classification.bucket == "needs_review":
            review_updates.append((row.id, "needs_review"))
            continue

        classified_counts[classification.bucket] += 1
        classified_updates.append(
            (
                row.id,
                classification.alias_kind or row.alias_kind,
                classification.match_policy or row.match_policy,
                row.surfaceable
                if classification.surfaceable is None
                else classification.surfaceable,
                classification.source or (row.source or ""),
                classification.review_status or row.review_status,
            )
        )

    if not dry_run and (classified_updates or review_updates):
        apply_classification_updates(
            conn,
            classified_updates=classified_updates,
            review_updates=review_updates,
            batch_size=batch_size,
        )

    curated_entity_types = load_curated_entity_types()
    entity_updates = [
        derive_entity_features(row, curated_entity_types)
        for row in load_entity_feature_rows(conn)
    ]
    if not dry_run and entity_updates:
        apply_entity_feature_updates(
            conn,
            updates=entity_updates,
            batch_size=batch_size,
        )

    registry_client.save()

    runtime_seconds = time.monotonic() - started_at
    _print_summary(
        scanned=len(rows),
        classified_counts=classified_counts,
        needs_review=len(review_updates),
        manual_skipped=manual_skipped,
        registry_client=registry_client,
        runtime_seconds=runtime_seconds,
    )

    return {
        "scanned": len(rows),
        "classified": sum(classified_counts.values()),
        "classified_counts": classified_counts,
        "needs_review": len(review_updates),
        "manual_skipped": manual_skipped,
        "entity_features_updated": len(entity_updates),
        "registry_api_calls": registry_client.api_calls,
        "registry_cached": registry_client.cached,
        "runtime_seconds": runtime_seconds,
    }


def build_arg_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--db-url", default=DEFAULT_DB_URL, help="Postgres connection URL")
    parser.add_argument(
        "--dry-run",
        action="store_true",
        help="Print the derived summary without writing updates",
    )
    parser.add_argument(
        "--query-registries",
        action="store_true",
        default=_env_bool("PIPELINE_ENRICH_QUERY_REGISTRIES", False),
        help="Enable HTTP lookups against npm, PyPI, and crates.io",
    )
    parser.add_argument(
        "--batch-size",
        type=int,
        default=DEFAULT_BATCH_SIZE,
        help="Rows per batched UPDATE",
    )
    parser.add_argument(
        "--force",
        action="store_true",
        default=_env_bool("PIPELINE_ENRICH_FORCE", False),
        help="Re-derive even when a row already has a non-default source. "
        "WARNING: will overwrite manually-curated rows too.",
    )
    parser.add_argument(
        "--reclassify-auto",
        action="store_true",
        default=_env_bool("PIPELINE_ENRICH_RECLASSIFY_AUTO", False),
        help=(
            "Re-derive pipeline-authored rows (source in AUTO_SOURCES) even "
            "when alias_kind/review_status are already set. Manual edits are "
            "preserved. Use this after shipping classification changes so "
            "already-enriched rows pick up the new rules."
        ),
    )
    return parser


def main(argv: list[str] | None = None) -> int:
    args = build_arg_parser().parse_args(argv)
    if args.batch_size <= 0:
        raise SystemExit("--batch-size must be positive")

    import psycopg2

    conn = psycopg2.connect(args.db_url)
    try:
        run(
            conn,
            dry_run=args.dry_run,
            query_registries=args.query_registries,
            batch_size=args.batch_size,
            force=args.force,
            reclassify_auto=args.reclassify_auto,
        )
    finally:
        conn.close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

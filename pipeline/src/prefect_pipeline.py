#!/usr/bin/env python3
"""Prefect orchestration for the TechPulse batch ETL.

Full pipeline
-------------
  Stage 1   — Ingest   : fetch raw signals from external APIs/datasets → parquet
  Stage 2   — Resolve  : entity resolution → entity_snapshot.parquet
  Stage 3   — Load     : upsert entity snapshot into Postgres (idempotent)
  Stage 3.5 — Enrich   : derive edges directly from loaded DB state
                         (e.g. semantically_related via pgvector top-K;
                         graceful no-op when prerequisite tables are empty)
  Stage 4   — Features : compute offline graph + trend features (idempotent)
  Stage 5   — Index    : build/refresh MeiliSearch technology index (idempotent)
  Stage 6   — Train    : (optional) build labels + train ML ranker (PIPELINE_TRAIN=1)

Idempotency
-----------
Ingestion steps (Stage 1–2) are skipped when their output parquet already
exists and is younger than PIPELINE_MAX_PARQUET_AGE_HOURS (default 24 h).
Set PIPELINE_FORCE=1 to bypass all parquet-level skips.

Stages 3–5 each carry their own idempotency checks and are safe to re-run.

Partial runs
------------
Callers can run a subset of stages via PIPELINE_STAGES (CSV) or via spec.stages
in PIPELINE_RUN_SPEC_JSON. Unlisted stages' steps are dropped from the plan.
Successful ingest/resolve outputs are mirrored into TECHPULSE_CACHE_ROOT/parquet/
so downstream-only runs (e.g. PIPELINE_STAGES=load,features,index) can reuse
cached source data even after the runner workspace has been cleaned.

Env vars
--------
  PIPELINE_FORCE                  "1" to skip all parquet-existence checks
  PIPELINE_STAGES                 CSV subset of {ingest,resolve,load,enrich,features,index}
  PIPELINE_MAX_PARQUET_AGE_HOURS  Hours before a parquet is considered stale (default 24)
  PIPELINE_SKIP_GH_ARCHIVE        "1" to skip GitHub Archive ingest
  PIPELINE_SKIP_HF                "1" to skip HuggingFace-backed ingests
  TECHPULSE_CORPUS_PROFILE        smoke | homelab_small | homelab_full
  TECHPULSE_CACHE_ROOT            Durable cache root for staged parquets + HF downloads
  DATABASE_URL                    Postgres URL used by load + feature + index steps
  MEILI_URL                       MeiliSearch base URL (index step)
  MEILI_MASTER_KEY                MeiliSearch master key (index step)
  PIPELINE_TRAIN                  "1" to enable Stage 6 ML training after features
  PIPELINE_MODEL_ID               Model ID for training (default: engagement-lgbm-v1)
"""

from __future__ import annotations

import json
import os
import shlex
import subprocess
import sys
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Optional

from prefect import flow, get_run_logger, task

ROOT_DIR = Path(__file__).resolve().parents[2]

# ---------------------------------------------------------------------------
# Corpus profiles
# ---------------------------------------------------------------------------
CORPUS_PROFILES: dict[str, dict[str, str]] = {
    "smoke": {
        "PIPELINE_SKIP_GH_ARCHIVE": "1",
        "PIPELINE_SKIP_HF": "1",
        "PIPELINE_WIKIDATA_LIMIT": "500",
    },
    "homelab_small": {
        "PIPELINE_GH_ARCHIVE_MAX_EVENTS": "20000",
        "PIPELINE_GITHUB_MAX_ROWS": "100000",
        "PIPELINE_HN_MAX_ROWS": "50000",
        "PIPELINE_WIKIDATA_LIMIT": "5000",
    },
    "homelab_full": {
        # Consume as much of each source as alpha can reasonably handle.
        # Must match services/admin-service/.../presets/homelab_full.yaml —
        # the parity test will fail if either drifts.
        "PIPELINE_GH_ARCHIVE_MAX_EVENTS": "5000000",
        "PIPELINE_GITHUB_MAX_ROWS": "10000000",
        "PIPELINE_HN_MAX_ROWS": "42000000",
        "PIPELINE_WIKIDATA_LIMIT": "50000",
    },
}

DEFAULT_CACHE_ROOT = Path.home() / ".cache" / "techpulse"
DEFAULT_UV_CACHE_DIR = Path.home() / ".cache" / "uv"
DEFAULT_HF_HOME = Path.home() / ".cache" / "huggingface"


# ---------------------------------------------------------------------------
# PipelineStep
# ---------------------------------------------------------------------------


KNOWN_STAGES: tuple[str, ...] = (
    "ingest",
    "resolve",
    "load",
    "enrich",
    "features",
    "index",
    "train",
    "verify",
)


@dataclass(frozen=True)
class PipelineStep:
    """One executable batch step in the Prefect DAG."""

    name: str
    script: str
    # Coarse-grained stage tag used by the partial-trigger filter.
    # Must be one of KNOWN_STAGES.
    stage: str = "ingest"
    env_overrides: dict[str, str] = field(default_factory=dict)
    # Relative path (from ROOT_DIR) to expected output parquet.
    # When set, the step is skipped if the file is fresh and PIPELINE_FORCE is off.
    output_parquet: Optional[str] = None
    # Extra CLI args passed to the script after the interpreter invocation.
    # Used when a step needs flags beyond env vars.
    cli_args: tuple[str, ...] = ()


# ---------------------------------------------------------------------------
# Helpers
# ---------------------------------------------------------------------------


def _cache_environment() -> dict[str, str]:
    env = os.environ.copy()
    env.setdefault("TECHPULSE_CACHE_ROOT", str(DEFAULT_CACHE_ROOT))
    env.setdefault("UV_CACHE_DIR", str(DEFAULT_UV_CACHE_DIR))
    env.setdefault("HF_HOME", str(DEFAULT_HF_HOME))
    env.setdefault("HF_DATASETS_CACHE", str(Path(env["HF_HOME"]) / "datasets"))
    env.setdefault("HF_HUB_CACHE", str(Path(env["HF_HOME"]) / "hub"))
    env.setdefault("PYTHONUNBUFFERED", "1")
    for key in (
        "TECHPULSE_CACHE_ROOT",
        "UV_CACHE_DIR",
        "HF_HOME",
        "HF_DATASETS_CACHE",
        "HF_HUB_CACHE",
    ):
        Path(env[key]).mkdir(parents=True, exist_ok=True)
    return env


def _apply_corpus_profile() -> str | None:
    profile_name = os.getenv("TECHPULSE_CORPUS_PROFILE")
    if not profile_name:
        return None
    profile = CORPUS_PROFILES.get(profile_name)
    if profile is None:
        valid = ", ".join(sorted(CORPUS_PROFILES))
        raise ValueError(f"Unknown corpus profile '{profile_name}'. Valid: {valid}")
    for key, value in profile.items():
        os.environ.setdefault(key, value)
    return profile_name


# Mapping from PipelineRunSpec source names to pipeline env vars
_SOURCE_ENV_MAP: dict[str, dict[str, str]] = {
    "wikidata": {"maxRows": "PIPELINE_WIKIDATA_LIMIT"},
    "gh_archive": {"maxEvents": "PIPELINE_GH_ARCHIVE_MAX_EVENTS", "_skip": "PIPELINE_SKIP_GH_ARCHIVE"},
    "github_hf": {"maxRows": "PIPELINE_GITHUB_MAX_ROWS", "_skip": "PIPELINE_SKIP_HF"},
    "hn_hf": {"maxRows": "PIPELINE_HN_MAX_ROWS", "_skip": "PIPELINE_SKIP_HF"},
}


def _apply_run_spec_json() -> bool:
    """Apply PipelineRunSpec from PIPELINE_RUN_SPEC_JSON env var.

    Returns True if spec was applied, False if env var was not set.
    Falls through to TECHPULSE_CORPUS_PROFILE if not present.
    """
    spec_json = os.getenv("PIPELINE_RUN_SPEC_JSON")
    if not spec_json:
        return False

    spec = json.loads(spec_json)

    # Apply force / maxParquetAgeHours
    if spec.get("force"):
        os.environ.setdefault("PIPELINE_FORCE", "1")
    max_age = spec.get("maxParquetAgeHours")
    if max_age is not None:
        os.environ.setdefault("PIPELINE_MAX_PARQUET_AGE_HOURS", str(max_age))

    # Apply stage filter — spec.stages wins over PIPELINE_STAGES env.
    stages = spec.get("stages")
    if stages:
        os.environ["PIPELINE_STAGES"] = ",".join(stages)

    # Apply source configs
    sources = spec.get("sources", {})
    for source_name, config in sources.items():
        env_map = _SOURCE_ENV_MAP.get(source_name, {})
        if not config.get("enabled", True):
            skip_key = env_map.get("_skip")
            if skip_key:
                os.environ.setdefault(skip_key, "1")
            continue
        for field_name, env_key in env_map.items():
            if field_name.startswith("_"):
                continue
            value = config.get(field_name)
            if value is not None:
                os.environ.setdefault(env_key, str(value))

    return True


def _resolve_active_stages() -> set[str]:
    """Return the set of stages that should actually run.

    Resolution order:
      1. PIPELINE_STAGES env var (comma-separated)  — populated by spec.stages
         or set directly for local/CLI invocations.
      2. If unset or empty, all KNOWN_STAGES run.

    Unknown stage names raise ValueError — silent typos were the whole reason
    spec.stages was previously ignored.
    """
    raw = os.getenv("PIPELINE_STAGES", "").strip()
    if not raw:
        return set(KNOWN_STAGES)
    requested = {s.strip() for s in raw.split(",") if s.strip()}
    unknown = requested - set(KNOWN_STAGES)
    if unknown:
        raise ValueError(
            f"Unknown pipeline stage(s): {sorted(unknown)}. Valid: {list(KNOWN_STAGES)}"
        )
    return requested


def _active_profile() -> str:
    """Resolve the corpus profile name used to scope the parquet cache.

    Falls back to 'default' when no profile is set so the cache is always
    scoped — a legacy cache that lived at `parquet/foo.parquet` would be a
    stale cross-profile hit once profiles are enabled.
    """
    return os.getenv("TECHPULSE_CORPUS_PROFILE", "default")


def _cached_parquet_path(relative_path: str) -> Optional[Path]:
    """Return the durable cache path for a workspace-relative parquet, or None if cache is off.

    Cache is scoped by corpus profile so small/full/smoke runs never read
    each other's output: /var/cache/techpulse/parquet/<profile>/<basename>.parquet.
    """
    cache_root = os.getenv("TECHPULSE_CACHE_ROOT", "")
    if not cache_root:
        return None
    return (
        Path(cache_root)
        / "parquet"
        / _active_profile()
        / Path(relative_path).name
    )


def _parquet_path_meta(p: Path) -> tuple[bool, int, float]:
    """Return (exists_and_nonempty, total_size_bytes, newest_mtime) for a parquet output.

    Handles both layouts:
      - Single file: ``foo.parquet`` → stat directly.
      - Partitioned directory: ``foo.parquet/part-*.parquet`` → sum sizes,
        max of the part mtimes. The directory's own mtime can lag behind
        its children's, so we read from the parts.

    Empty directories (no matching parts) count as not-populated.
    """
    if not p.exists():
        return (False, 0, 0.0)
    if p.is_file():
        st = p.stat()
        return (st.st_size > 0, st.st_size, st.st_mtime)
    parts = list(p.glob("part-*.parquet"))
    if not parts:
        return (False, 0, 0.0)
    stats = [pp.stat() for pp in parts]
    total_bytes = sum(s.st_size for s in stats)
    newest_mtime = max(s.st_mtime for s in stats)
    return (total_bytes > 0, total_bytes, newest_mtime)


def _parquet_is_current(relative_path: str, max_age_hours: float) -> bool:
    """Return True if the parquet exists (in workspace or cache), is non-empty, and fresh.

    If found in the persistent cache but missing from the workspace, restores it
    into the workspace so downstream steps can use it. Works for both single-file
    and partitioned-directory layouts (HN slice-and-flush uses a directory).
    """
    import shutil

    p = ROOT_DIR / relative_path
    cached = _cached_parquet_path(relative_path)
    if cached is not None:
        cached_ok, _, _ = _parquet_path_meta(cached)
        workspace_ok, _, _ = _parquet_path_meta(p)
        if cached_ok and not workspace_ok:
            p.parent.mkdir(parents=True, exist_ok=True)
            if cached.is_file():
                shutil.copy2(cached, p)
            else:
                # Directory restore: clear any stale workspace remnant first,
                # then copytree so the part-*.parquet layout is preserved.
                if p.exists():
                    if p.is_file():
                        p.unlink()
                    else:
                        shutil.rmtree(p)
                shutil.copytree(cached, p)
    ok, _, newest_mtime = _parquet_path_meta(p)
    if not ok:
        return False
    return (time.time() - newest_mtime) / 3600 < max_age_hours


def _mirror_to_cache(relative_path: str) -> Optional[Path]:
    """Copy a freshly-produced parquet (or partitioned dir) into the durable cache.

    Called after a successful step so the next run (including on a cleaned
    self-hosted runner workspace) can restore the file via ``_parquet_is_current``.
    Returns the cache path written, or None if caching is disabled / source is missing.
    """
    import shutil

    src = ROOT_DIR / relative_path
    ok, _, _ = _parquet_path_meta(src)
    if not ok:
        return None
    cached = _cached_parquet_path(relative_path)
    if cached is None:
        return None
    cached.parent.mkdir(parents=True, exist_ok=True)
    if src.is_file():
        shutil.copy2(src, cached)
    else:
        # Replace any prior cache entry to avoid mixing stale + fresh parts.
        if cached.exists():
            if cached.is_file():
                cached.unlink()
            else:
                shutil.rmtree(cached)
        shutil.copytree(src, cached)
    return cached


# ---------------------------------------------------------------------------
# Pipeline plan
# ---------------------------------------------------------------------------


def build_pipeline_plan() -> tuple[list[PipelineStep], list[str]]:
    """Return the ordered list of runnable steps and informational skip messages."""
    # Prefer PIPELINE_RUN_SPEC_JSON; fall back to TECHPULSE_CORPUS_PROFILE
    if not _apply_run_spec_json():
        _apply_corpus_profile()

    force = os.getenv("PIPELINE_FORCE", "0") == "1"
    max_age = float(os.getenv("PIPELINE_MAX_PARQUET_AGE_HOURS", "24"))
    active_stages = _resolve_active_stages()

    # Prelude: wipe data/coverage/ so orphaned per-source files from a prior
    # run (after a source was renamed or removed) don't leak into this run's
    # summary.  Individual ingest steps recreate the directory as they write.
    # Only run the reset when 'ingest' is in scope — a pure load/features run
    # should preserve the coverage from the last ingest.
    if "ingest" in active_stages:
        try:
            sys.path.insert(0, str(ROOT_DIR / "pipeline" / "src"))
            from _coverage import reset_coverage
            reset_coverage()
        except Exception as e:  # noqa: BLE001
            # Coverage reset must never block the plan build.
            print(f"[pipeline] WARNING: reset_coverage failed: {e}", file=sys.stderr)

    steps: list[PipelineStep] = []
    skip_messages: list[str] = []

    def _maybe_add(step: PipelineStep) -> None:
        """Add step, or log a skip message if stage-filtered or parquet output is current."""
        if step.stage not in active_stages:
            skip_messages.append(
                f"Skipping '{step.name}' (stage={step.stage}): "
                f"not in active stages {sorted(active_stages)}."
            )
            return
        if (
            not force
            and step.output_parquet is not None
            and _parquet_is_current(step.output_parquet, max_age)
        ):
            skip_messages.append(
                f"Skipping '{step.name}': {step.output_parquet} exists "
                f"and is < {max_age:.0f} h old. Set PIPELINE_FORCE=1 to re-ingest."
            )
        else:
            steps.append(step)

    # ---- Stage 1: Ingestion ------------------------------------------------

    _maybe_add(
        PipelineStep(
            name="Ingest Wikidata",
            script="pipeline/src/ingest_wikidata.py",
            stage="ingest",
            env_overrides={"OUTPUT_PATH": "data/tech_entities_wikidata.parquet"},
            output_parquet="data/tech_entities_wikidata.parquet",
        )
    )
    _maybe_add(
        PipelineStep(
            name="Ingest Stack Overflow Survey",
            script="pipeline/src/ingest_so.py",
            stage="ingest",
            env_overrides={"OUTPUT_PATH": "data/survey_signals.parquet"},
            output_parquet="data/survey_signals.parquet",
        )
    )
    _maybe_add(
        PipelineStep(
            name="Ingest Deps.dev",
            script="pipeline/src/ingest_deps.py",
            stage="ingest",
            env_overrides={"OUTPUT_PATH": "data/package_metadata.parquet"},
            output_parquet="data/package_metadata.parquet",
        )
    )

    # Curated essentials: specs / foundations / CNCF-adjacent tools Wikidata
    # filters out.  Tiny deterministic YAML→parquet lift; uses the normal
    # parquet-age gate so it skips when its output is fresh.
    _maybe_add(
        PipelineStep(
            name="Ingest Curated Entities",
            script="pipeline/src/ingest_curated.py",
            stage="ingest",
            env_overrides={"OUTPUT_PATH": "data/curated_entities.parquet"},
            output_parquet="data/curated_entities.parquet",
        )
    )

    if os.getenv("PIPELINE_SKIP_GH_ARCHIVE", "0") == "1":
        skip_messages.append("PIPELINE_SKIP_GH_ARCHIVE=1 — skipping GH Archive ingest.")
    else:
        _maybe_add(
            PipelineStep(
                name="Ingest GH Archive",
                script="pipeline/src/ingest_gh_archive.py",
                stage="ingest",
                env_overrides={
                    "OUTPUT_PATH": "data/gh_archive_events.parquet",
                    "MAX_EVENTS": os.getenv("PIPELINE_GH_ARCHIVE_MAX_EVENTS", "20000"),
                },
                output_parquet="data/gh_archive_events.parquet",
            )
        )

    if os.getenv("PIPELINE_SKIP_HF", "0") == "1":
        skip_messages.append("PIPELINE_SKIP_HF=1 — skipping HuggingFace-backed ingests.")
    elif os.getenv("HF_TOKEN"):
        _maybe_add(
            PipelineStep(
                name="Ingest GitHub Dataset",
                script="pipeline/src/ingest_github.py",
                stage="ingest",
                env_overrides={
                    "OUTPUT_PATH": "data/technologies.parquet",
                    "MAX_ROWS": os.getenv("PIPELINE_GITHUB_MAX_ROWS", "500000"),
                },
                output_parquet="data/technologies.parquet",
            )
        )
        _maybe_add(
            PipelineStep(
                name="Ingest Hacker News Dataset",
                script="pipeline/src/ingest_hn.py",
                stage="ingest",
                env_overrides={
                    "OUTPUT_PATH": "data/discussion_signals.parquet",
                    "MAX_ROWS": os.getenv("PIPELINE_HN_MAX_ROWS", "100000"),
                },
                output_parquet="data/discussion_signals.parquet",
            )
        )
    else:
        skip_messages.append("HF_TOKEN not set — skipping HuggingFace-backed ingests.")

    # Live HN ingest (Algolia/Firebase).  Independent of HF_TOKEN — the live
    # API is public.  Output goes to a SEPARATE directory from the HF ingest
    # above (discussion_signals_live.parquet vs discussion_signals.parquet)
    # so the two can run in parallel without partition races.
    # Skipped only if the operator opts out explicitly via PIPELINE_SKIP_HN_LIVE.
    if os.getenv("PIPELINE_SKIP_HN_LIVE", "0") == "1":
        skip_messages.append(
            "PIPELINE_SKIP_HN_LIVE=1 — skipping live HN Algolia/Firebase ingest."
        )
    else:
        _maybe_add(
            PipelineStep(
                name="Ingest Hacker News Live",
                script="pipeline/src/ingest_hn_live.py",
                stage="ingest",
                env_overrides={
                    "OUTPUT_PATH": "data/discussion_signals_live.parquet",
                    "HN_LIVE_SOURCE": os.getenv("HN_LIVE_SOURCE", "algolia"),
                    "HN_LIVE_WINDOW_DAYS": os.getenv("HN_LIVE_WINDOW_DAYS", "30"),
                },
                output_parquet="data/discussion_signals_live.parquet",
            )
        )

    # ---- Stage 2: Entity resolution ----------------------------------------

    _maybe_add(
        PipelineStep(
            name="Resolve Canonical Entities",
            script="pipeline/src/resolve_entities.py",
            stage="resolve",
            env_overrides={
                "ENTITY_SNAPSHOT_PATH": "data/entity_snapshot.parquet",
                "ENTITY_ALIAS_PATH": "data/entity_aliases.parquet",
                "ENTITY_AUDIT_PATH": "data/entity_resolution_pairs.parquet",
            },
            output_parquet="data/entity_snapshot.parquet",
        )
    )

    # ---- Stage 2.5: Edge extraction ------------------------------------------
    # Derive relationship edges from ingested data. These depend on entity
    # resolution (need entity IDs) but must run before Postgres load (which
    # now also loads edges). Grouped with the 'resolve' stage — edges are a
    # product of resolution, not of the Postgres load.

    # Dependency edges from deps.dev packages
    _maybe_add(
        PipelineStep(
            name="Extract Dependency Edges",
            script="pipeline/src/extract_dependency_edges.py",
            stage="resolve",
            env_overrides={
                "ENTITY_SNAPSHOT_PATH": "data/entity_snapshot.parquet",
                "PACKAGE_METADATA_PATH": "data/package_metadata.parquet",
                "OUTPUT_PATH": "data/edges/dependency_edges.parquet",
            },
            output_parquet="data/edges/dependency_edges.parquet",
        )
    )

    # Co-occurrence edges from SO Survey (technologies used together)
    _maybe_add(
        PipelineStep(
            name="Extract Co-occurrence Edges",
            script="pipeline/src/extract_cooccurrence_edges.py",
            stage="resolve",
            env_overrides={
                "ENTITY_SNAPSHOT_PATH": "data/entity_snapshot.parquet",
                "OUTPUT_PATH": "data/edges/cooccurrence_edges.parquet",
            },
            output_parquet="data/edges/cooccurrence_edges.parquet",
        )
    )

    # Co-mention edges from HN titles
    if not os.getenv("PIPELINE_SKIP_HF", "0") == "1":
        _maybe_add(
            PipelineStep(
                name="Extract Co-mention Edges",
                script="pipeline/src/extract_comention_edges.py",
                stage="resolve",
                env_overrides={
                    "ENTITY_SNAPSHOT_PATH": "data/entity_snapshot.parquet",
                    "HN_SIGNALS_PATH": "data/discussion_signals.parquet",
                    "OUTPUT_PATH": "data/edges/comention_edges.parquet",
                },
                output_parquet="data/edges/comention_edges.parquet",
            )
        )

    # ---- Stage 3–5: control-plane steps (always scheduled; self-idempotent) -

    db_url = os.getenv(
        "DATABASE_URL", "postgresql://techpulse:techpulse@localhost:5432/techpulse"
    )

    # Stage 3: load entity snapshot → Postgres.
    # load_postgres.py skips when entity count in Postgres matches parquet.
    load_env: dict[str, str] = {"DATABASE_URL": db_url}
    if force:
        load_env["_PIPELINE_FORCE_LOAD"] = "1"  # forwarded as --force flag below

    _maybe_add(
        PipelineStep(
            name="Load Postgres",
            script="pipeline/src/load_postgres.py",
            stage="load",
            env_overrides=load_env,
        )
    )

    # Stage 3b: compute per-tech weekly mention signals from HN + GH Archive → trend_metric.
    # Always runs (idempotent via ON CONFLICT DO UPDATE).
    _maybe_add(
        PipelineStep(
            name="Compute Mention Signals",
            script="pipeline/src/compute_mention_signals.py",
            stage="load",
            env_overrides={"DATABASE_URL": db_url},
        )
    )

    # ---- Stage 3.5 (enrich): graph enrichment from already-loaded state ----
    # Runs AFTER load (so the technology + technology_embedding tables are
    # populated) and BEFORE features (so graph-feature computation sees the
    # new edges). Direct DB upsert — no intermediate parquet.
    # --reclassify-auto tells enrich_alias_metadata to re-derive rows it
    # previously authored itself (source in AUTO_SOURCES) every run. This
    # keeps the catalog in sync with classify_alias whenever the rules
    # evolve. Manually-curated rows (source outside AUTO_SOURCES) are never
    # touched, so hand-edits stay durable.
    _maybe_add(
        PipelineStep(
            name="Enrich Alias Metadata",
            script="pipeline/src/enrich_alias_metadata.py",
            stage="enrich",
            env_overrides={"DATABASE_URL": db_url},
            cli_args=("--reclassify-auto",),
        )
    )

    _maybe_add(
        PipelineStep(
            name="Extract Semantic Edges",
            script="pipeline/src/extract_semantic_edges.py",
            stage="enrich",
            env_overrides={"DATABASE_URL": db_url},
        )
    )

    # Phantom cleanup: set suppressed_at on technology rows whose canonical_name
    # matches data/seeds/entity_stop_phrases.yaml. Reversible (suppressed_at
    # = NULL un-suppresses), so running in the pipeline is safe.
    #
    # Two steps: dry-run first (produces data/cleanup/<date>_phantom_candidates.csv)
    # then confirm (reads that CSV as a safety gate). Running them sequentially
    # in the DAG preserves the script's dry-run-before-confirm invariant while
    # still fully automating the suppression.
    _maybe_add(
        PipelineStep(
            name="Cleanup Phantom Entities (dry-run)",
            script="pipeline/src/cleanup_phantom_entities.py",
            stage="enrich",
            env_overrides={"DATABASE_URL": db_url},
        )
    )
    _maybe_add(
        PipelineStep(
            name="Cleanup Phantom Entities (confirm)",
            script="pipeline/src/cleanup_phantom_entities.py",
            stage="enrich",
            env_overrides={"DATABASE_URL": db_url},
            cli_args=("--confirm",),
        )
    )

    # Stage 4: offline feature computation.
    # run_feature_jobs.py skips when the snapshot version already exists.
    # --promote=bootstrap makes the fresh snapshot the new active one without
    # gating on evaluation thresholds; without it, active_feature_snapshot stays
    # pinned to whatever was first promoted and subsequent runs are ignored.
    # Use a large window (10 years) so historical HN/GH Archive data is included
    # in trend score computation rather than being cut off at the 90-day default.
    _maybe_add(
        PipelineStep(
            name="Run Feature Jobs",
            script="pipeline/src/run_feature_jobs.py",
            stage="features",
            env_overrides={"DATABASE_URL": db_url, "PIPELINE_TREND_WINDOW_DAYS": "3650"},
            cli_args=("--promote=bootstrap", "--surface=trending_now"),
        )
    )

    # Stage 5: MeiliSearch index.
    # build_search_index.py skips when doc count == entity count.
    meili_env: dict[str, str] = {"DATABASE_URL": db_url}
    for var in ("MEILI_URL", "MEILI_MASTER_KEY"):
        if os.getenv(var):
            meili_env[var] = os.environ[var]

    _maybe_add(
        PipelineStep(
            name="Build Search Index",
            script="pipeline/src/build_search_index.py",
            stage="index",
            env_overrides=meili_env,
        )
    )

    # Stage 6 (optional): ML model training.
    # Gated behind PIPELINE_TRAIN=1 env var. Runs after feature jobs so
    # the snapshot is available for training labels and model evaluation.
    # Scripts auto-resolve the latest snapshot version from the DB when
    # --snapshot-ver is not provided.
    if os.getenv("PIPELINE_TRAIN", "0") == "1":
        train_env: dict[str, str] = {"DATABASE_URL": db_url}
        model_id = os.getenv("PIPELINE_MODEL_ID", "engagement-lgbm-v1")

        _maybe_add(
            PipelineStep(
                name="Build Training Labels",
                script="pipeline/src/build_training_labels.py",
                stage="train",
                env_overrides=train_env,
                cli_args=(f"--db-url={db_url}",),
            )
        )
        _maybe_add(
            PipelineStep(
                name="Train Engagement Ranker",
                script="pipeline/src/train_engagement_ranker.py",
                stage="train",
                env_overrides=train_env,
                cli_args=(f"--model-id={model_id}", f"--db-url={db_url}"),
            )
        )
        # Item embeddings (Track B, PR #61). Independent of labels/training —
        # the Labels→Rest partitioning in build_pipeline_plan lets this run
        # in parallel with Train Engagement Ranker inside the train stage.
        _maybe_add(
            PipelineStep(
                name="Compute Embeddings",
                script="pipeline/src/compute_embeddings.py",
                stage="train",
                env_overrides=train_env,
                cli_args=(f"--db-url={db_url}",),
            )
        )

    # ---- Stage 7: Verify — coverage gate ----------------------------------
    # Reads data/coverage/*.json and fails the run if any required source is
    # missing or reports zero rows.  Defaults to requiring hn + hn_mentions;
    # override via PIPELINE_REQUIRED_SOURCES=... (or empty to disable).
    verify_env: dict[str, str] = {}
    for var in ("PIPELINE_REQUIRED_SOURCES", "TECHPULSE_CORPUS_PROFILE"):
        if os.getenv(var) is not None:
            verify_env[var] = os.environ[var]
    _maybe_add(
        PipelineStep(
            name="Coverage Gate",
            script="pipeline/src/coverage_gate.py",
            stage="verify",
            env_overrides=verify_env,
        )
    )

    return steps, skip_messages


# ---------------------------------------------------------------------------
# Prefect task / flow
# ---------------------------------------------------------------------------


@dataclass
class StepMetrics:
    """Metrics collected for a single pipeline step."""

    name: str
    script: str
    status: str = "pending"  # pending, running, succeeded, failed, skipped
    started_at: float = 0.0
    finished_at: float = 0.0
    duration_seconds: float = 0.0
    exit_code: int = -1
    output_parquet: Optional[str] = None
    output_rows: int = 0
    output_bytes: int = 0

    def to_dict(self) -> dict:
        return {
            "name": self.name,
            "script": self.script,
            "status": self.status,
            "duration_seconds": round(self.duration_seconds, 2),
            "exit_code": self.exit_code,
            "output_parquet": self.output_parquet,
            "output_rows": self.output_rows,
            "output_bytes": self.output_bytes,
        }


def _count_parquet_rows(path: str) -> tuple[int, int]:
    """Return (row_count, total_bytes) for a parquet output, or (0, 0) if missing.

    Handles both single-file and partitioned-directory layouts (e.g. HN's
    ``discussion_signals.parquet/part-*.parquet`` from the slice-and-flush
    ingest).
    """
    import polars as pl

    p = ROOT_DIR / path
    ok, total_bytes, _ = _parquet_path_meta(p)
    if not ok:
        return 0, total_bytes
    try:
        scan_target = str(p / "part-*.parquet") if p.is_dir() else p
        rows = pl.scan_parquet(scan_target).select(pl.len()).collect()[0, 0]
        return rows, total_bytes
    except Exception:
        return 0, total_bytes


def _emit_metrics_summary(
    step_metrics: list[StepMetrics],
    skip_messages: list[str],
    total_duration: float,
) -> None:
    """Emit a structured JSON metrics summary to stdout and a metrics file."""
    summary = {
        "pipeline": "techpulse-batch",
        "source_run_id": os.getenv("SOURCE_RUN_ID"),
        "total_duration_seconds": round(total_duration, 2),
        "steps_scheduled": len(step_metrics),
        "steps_succeeded": sum(1 for m in step_metrics if m.status == "succeeded"),
        "steps_failed": sum(1 for m in step_metrics if m.status == "failed"),
        "steps_skipped": len(skip_messages),
        "steps": [m.to_dict() for m in step_metrics],
        "skipped": skip_messages,
    }

    # Collect artifact stats
    artifacts = {}
    for m in step_metrics:
        if m.output_parquet and m.output_rows > 0:
            artifacts[m.output_parquet] = {
                "rows": m.output_rows,
                "bytes": m.output_bytes,
            }
    # Also check edge outputs
    edges_dir = ROOT_DIR / "data" / "edges"
    if edges_dir.exists():
        total_edges = 0
        for ef in edges_dir.glob("*_edges.parquet"):
            rows, size = _count_parquet_rows(str(ef.relative_to(ROOT_DIR)))
            if rows > 0:
                artifacts[str(ef.relative_to(ROOT_DIR))] = {"rows": rows, "bytes": size}
                total_edges += rows
        summary["total_edge_count"] = total_edges

    summary["artifacts"] = artifacts

    # Write to metrics file
    metrics_path = ROOT_DIR / "data" / "pipeline_metrics.json"
    metrics_path.parent.mkdir(parents=True, exist_ok=True)
    with open(metrics_path, "w") as f:
        json.dump(summary, f, indent=2)

    return summary


@task(name="run-batch-step", retries=2, retry_delay_seconds=10)
def run_batch_step(step: PipelineStep) -> StepMetrics:
    """Run one batch script as a subprocess, streaming output to Prefect logs."""
    logger = get_run_logger()
    env = _cache_environment()
    env.update(step.env_overrides)

    metrics = StepMetrics(
        name=step.name,
        script=step.script,
        output_parquet=step.output_parquet,
    )

    # Forward --force to load_postgres when PIPELINE_FORCE was set.
    if step.script == "pipeline/src/load_postgres.py" and env.pop(
        "_PIPELINE_FORCE_LOAD", None
    ):
        command = [sys.executable, "-u", str(ROOT_DIR / step.script), "--force"]
    else:
        command = [sys.executable, "-u", str(ROOT_DIR / step.script)]

    # Append any step-specific CLI args (e.g. --promote=bootstrap for run_feature_jobs).
    if step.cli_args:
        command.extend(step.cli_args)

    logger.info("▶ [%s] starting", step.name)
    logger.info("  command: %s", shlex.join(command))

    metrics.status = "running"
    metrics.started_at = time.time()

    process = subprocess.Popen(  # noqa: S603
        command,
        cwd=ROOT_DIR,
        env=env,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        bufsize=1,
    )

    assert process.stdout is not None
    for raw_line in process.stdout:
        logger.info("[%s] %s", step.name, raw_line.rstrip())

    returncode = process.wait()
    metrics.finished_at = time.time()
    metrics.duration_seconds = metrics.finished_at - metrics.started_at
    metrics.exit_code = returncode

    if returncode != 0:
        metrics.status = "failed"
        logger.error(
            "✗ [%s] FAILED (exit=%d, %.1fs)",
            step.name, returncode, metrics.duration_seconds,
        )
        raise RuntimeError(f"{step.name} failed with exit code {returncode}")

    metrics.status = "succeeded"

    # Collect output parquet stats
    if step.output_parquet:
        rows, size = _count_parquet_rows(step.output_parquet)
        metrics.output_rows = rows
        metrics.output_bytes = size
        logger.info(
            "✓ [%s] OK (%.1fs, %d rows, %.1f KB)",
            step.name, metrics.duration_seconds, rows, size / 1024,
        )
        # Mirror to the durable cache so partial re-runs (e.g. --stages load,features,index)
        # can pick this up even after a runner workspace cleanup.
        cached = _mirror_to_cache(step.output_parquet)
        if cached is not None:
            logger.info("  cached → %s", cached)
    else:
        logger.info(
            "✓ [%s] OK (%.1fs)",
            step.name, metrics.duration_seconds,
        )

    return metrics


# ---------------------------------------------------------------------------
# Parallel DAG execution
# ---------------------------------------------------------------------------
#
# Stage dependencies (coarse):
#   ingest*  → resolve → load → mention_signals → features
#                                              ↘ index (parallel with features)
#
# Within 'ingest' all steps are independent and run in parallel.  Within
# 'resolve' the edge-extraction steps are independent of each other (they all
# depend on 'Resolve Canonical Entities') so they also run in parallel.
#
# We use Prefect's task.submit() + wait_for so step-level logs stay grouped
# per stage and failures surface naturally as raised exceptions.


def _execute_plan_parallel(
    steps: list[PipelineStep], logger
) -> list[StepMetrics]:
    """Run steps respecting stage-level dependencies with in-stage parallelism."""
    by_stage: dict[str, list[PipelineStep]] = {}
    for s in steps:
        by_stage.setdefault(s.stage, []).append(s)

    completed: list[StepMetrics] = []

    def _run_stage(stage_name: str) -> None:
        stage_steps = by_stage.get(stage_name, [])
        if not stage_steps:
            return

        # For 'resolve' the edge-extraction jobs depend on the entity snapshot,
        # so run 'Resolve Canonical Entities' first and the extractors after.
        if stage_name == "resolve":
            head = [s for s in stage_steps if "Resolve" in s.name]
            tail = [s for s in stage_steps if "Resolve" not in s.name]
            for s in head:
                logger.info("▶ stage=%s  %s", stage_name, s.name)
                completed.append(run_batch_step(s))
            if tail:
                logger.info(
                    "▶ stage=%s  parallel: %s",
                    stage_name,
                    ", ".join(s.name for s in tail),
                )
                futures = [run_batch_step.submit(s) for s in tail]
                for f in futures:
                    completed.append(f.result())
            return

        # 'enrich' has one hard dependency: Cleanup Phantom Entities
        # runs dry-run first (produces a CSV), then --confirm reads that
        # CSV as a safety gate. Running both in parallel makes the
        # confirm step refuse because the dry-run hasn't emitted yet.
        # Extract Semantic Edges is independent and can run in parallel
        # with the dry-run.
        if stage_name == "enrich":
            dry_run = [s for s in stage_steps if "dry-run" in s.name]
            confirm = [s for s in stage_steps if "confirm" in s.name]
            other = [s for s in stage_steps if s not in dry_run and s not in confirm]
            # phase 1: dry-run + semantic edges in parallel
            phase1 = dry_run + other
            if len(phase1) == 1:
                logger.info("▶ stage=%s  %s", stage_name, phase1[0].name)
                completed.append(run_batch_step(phase1[0]))
            elif phase1:
                logger.info(
                    "▶ stage=%s  parallel: %s",
                    stage_name,
                    ", ".join(s.name for s in phase1),
                )
                futures = [run_batch_step.submit(s) for s in phase1]
                for f in futures:
                    completed.append(f.result())
            # phase 2: confirm (reads CSV from phase 1)
            for s in confirm:
                logger.info("▶ stage=%s  %s", stage_name, s.name)
                completed.append(run_batch_step(s))
            return

        # 'load' steps have a hard dependency: Compute Mention Signals
        # looks up technology.id rows that Load Postgres writes, so the
        # signals step FK-fails if run in parallel. Serialize within stage.
        if stage_name == "load":
            head = [s for s in stage_steps if "Load Postgres" in s.name]
            tail = [s for s in stage_steps if "Load Postgres" not in s.name]
            for s in head + tail:
                logger.info("▶ stage=%s  %s", stage_name, s.name)
                completed.append(run_batch_step(s))
            return

        # 'train' steps have a hard dependency: Train Engagement Ranker reads
        # the labels_features-<snapshot>.npz produced by Build Training Labels.
        # Running in parallel makes Train FAIL on 'dataset not found' on the
        # first tick. Labels first, then Train (+ any embeddings-style step
        # that is independent can still parallelize with Train).
        if stage_name == "train":
            labels = [s for s in stage_steps if "Training Labels" in s.name]
            rest = [s for s in stage_steps if "Training Labels" not in s.name]
            for s in labels:
                logger.info("▶ stage=%s  %s", stage_name, s.name)
                completed.append(run_batch_step(s))
            if len(rest) == 1:
                logger.info("▶ stage=%s  %s", stage_name, rest[0].name)
                completed.append(run_batch_step(rest[0]))
            elif rest:
                logger.info(
                    "▶ stage=%s  parallel: %s",
                    stage_name,
                    ", ".join(s.name for s in rest),
                )
                futures = [run_batch_step.submit(s) for s in rest]
                for f in futures:
                    completed.append(f.result())
            return

        if len(stage_steps) == 1:
            s = stage_steps[0]
            logger.info("▶ stage=%s  %s", stage_name, s.name)
            completed.append(run_batch_step(s))
            return

        logger.info(
            "▶ stage=%s  parallel: %s",
            stage_name,
            ", ".join(s.name for s in stage_steps),
        )
        futures = [run_batch_step.submit(s) for s in stage_steps]
        for f in futures:
            completed.append(f.result())

    # Sequential stage order; parallelism happens within each stage.
    # (features and index could theoretically run in parallel but both write
    # to Postgres and would fight for the same connection pool — keep serial.)
    for stage_name in KNOWN_STAGES:
        _run_stage(stage_name)

    return completed


@flow(name="techpulse-batch-pipeline")
def techpulse_batch_pipeline() -> None:
    """Run the full TechPulse pipeline end-to-end with Prefect-managed retries.

    Stages:
      1.   Ingest       — fetch raw signals → parquet (skipped if parquet is current)
      2.   Resolve      — entity resolution → entity_snapshot.parquet
      2.5  Extract edges— derive relationship edges from ingested data
      3.   Load Postgres— upsert snapshot + edges → technology + tech_adjacency tables
      3.5  Enrich       — DB-native edge derivation (semantic top-K via pgvector)
      4.   Feature jobs — graph + trend features (skipped if snapshot already registered)
      5.   Search index — MeiliSearch index (skipped if doc count matches)
      6.   Train        — (optional, PIPELINE_TRAIN=1) build labels + train ML ranker
    """
    logger = get_run_logger()
    pipeline_start = time.time()
    steps, skip_messages = build_pipeline_plan()

    logger.info("╔══════════════════════════════════════════╗")
    logger.info("║     TechPulse Batch Pipeline             ║")
    logger.info("╚══════════════════════════════════════════╝")
    logger.info("Source run ID    : %s", os.getenv("SOURCE_RUN_ID", "(none)"))
    logger.info("Run spec JSON    : %s", "yes" if os.getenv("PIPELINE_RUN_SPEC_JSON") else "no")
    logger.info("Corpus profile   : %s", os.getenv("TECHPULSE_CORPUS_PROFILE", "(none)"))
    logger.info("Active stages    : %s", os.getenv("PIPELINE_STAGES") or "(all)")
    logger.info("Cache root       : %s", _cache_environment()["TECHPULSE_CACHE_ROOT"])
    logger.info("PIPELINE_FORCE   : %s", os.getenv("PIPELINE_FORCE", "0"))
    logger.info("Parquet max age  : %s h", os.getenv("PIPELINE_MAX_PARQUET_AGE_HOURS", "24"))
    logger.info("Steps scheduled  : %d", len(steps))
    logger.info("Steps skipped    : %d", len(skip_messages))

    for msg in skip_messages:
        logger.info("SKIP: %s", msg)

    logger.info("─" * 50)

    all_metrics = _execute_plan_parallel(steps, logger)

    pipeline_duration = time.time() - pipeline_start

    logger.info("─" * 50)
    logger.info("╔══════════════════════════════════════════╗")
    logger.info("║     Pipeline Summary                     ║")
    logger.info("╚══════════════════════════════════════════╝")

    summary = _emit_metrics_summary(all_metrics, skip_messages, pipeline_duration)

    for m in all_metrics:
        status_icon = "✓" if m.status == "succeeded" else "✗"
        row_info = f", {m.output_rows} rows" if m.output_rows > 0 else ""
        logger.info(
            "  %s %-30s %6.1fs%s",
            status_icon, m.name, m.duration_seconds, row_info,
        )

    if summary.get("total_edge_count", 0) > 0:
        logger.info("Total edges derived: %d", summary["total_edge_count"])

    logger.info("Total pipeline time: %.1fs", pipeline_duration)
    logger.info("Metrics written to : data/pipeline_metrics.json")
    logger.info("=== Pipeline complete ===")


if __name__ == "__main__":
    techpulse_batch_pipeline()

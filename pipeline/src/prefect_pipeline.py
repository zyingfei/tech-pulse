#!/usr/bin/env python3
"""Prefect orchestration for the TechPulse batch ETL.

Full pipeline
-------------
  Stage 1 — Ingest   : fetch raw signals from external APIs/datasets → parquet
  Stage 2 — Resolve  : entity resolution → entity_snapshot.parquet
  Stage 3 — Load     : upsert entity snapshot into Postgres (idempotent)
  Stage 4 — Features : compute offline graph + trend features (idempotent)
  Stage 5 — Index    : build/refresh MeiliSearch technology index (idempotent)

Idempotency
-----------
Ingestion steps (Stage 1–2) are skipped when their output parquet already
exists and is younger than PIPELINE_MAX_PARQUET_AGE_HOURS (default 24 h).
Set PIPELINE_FORCE=1 to bypass all parquet-level skips.

Stages 3–5 each carry their own idempotency checks and are safe to re-run.

Env vars
--------
  PIPELINE_FORCE                  "1" to skip all parquet-existence checks
  PIPELINE_MAX_PARQUET_AGE_HOURS  Hours before a parquet is considered stale (default 24)
  PIPELINE_SKIP_GH_ARCHIVE        "1" to skip GitHub Archive ingest
  PIPELINE_SKIP_HF                "1" to skip HuggingFace-backed ingests
  TECHPULSE_CORPUS_PROFILE        smoke | homelab_small | homelab_full
  DATABASE_URL                    Postgres URL used by load + feature + index steps
  MEILI_URL                       MeiliSearch base URL (index step)
  MEILI_MASTER_KEY                MeiliSearch master key (index step)
"""

from __future__ import annotations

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
        "PIPELINE_GH_ARCHIVE_MAX_EVENTS": "200000",
        "PIPELINE_GITHUB_MAX_ROWS": "2000000",
        "PIPELINE_HN_MAX_ROWS": "1000000",
        "PIPELINE_WIKIDATA_LIMIT": "50000",
    },
}

DEFAULT_CACHE_ROOT = Path.home() / ".cache" / "techpulse"
DEFAULT_UV_CACHE_DIR = Path.home() / ".cache" / "uv"
DEFAULT_HF_HOME = Path.home() / ".cache" / "huggingface"


# ---------------------------------------------------------------------------
# PipelineStep
# ---------------------------------------------------------------------------


@dataclass(frozen=True)
class PipelineStep:
    """One executable batch step in the Prefect DAG."""

    name: str
    script: str
    env_overrides: dict[str, str] = field(default_factory=dict)
    # Relative path (from ROOT_DIR) to expected output parquet.
    # When set, the step is skipped if the file is fresh and PIPELINE_FORCE is off.
    output_parquet: Optional[str] = None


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


def _parquet_is_current(relative_path: str, max_age_hours: float) -> bool:
    """Return True if the parquet exists (in workspace or cache), is non-empty, and fresh.

    If found in the persistent cache but missing from the workspace, copies it
    into the workspace so downstream steps can use it.
    """
    p = ROOT_DIR / relative_path
    cache_root = os.getenv("TECHPULSE_CACHE_ROOT", "")
    if cache_root:
        cached = Path(cache_root) / "parquet" / Path(relative_path).name
        if cached.exists() and cached.stat().st_size > 0:
            if not p.exists() or p.stat().st_size == 0:
                p.parent.mkdir(parents=True, exist_ok=True)
                import shutil
                shutil.copy2(cached, p)
    if not p.exists() or p.stat().st_size == 0:
        return False
    return (time.time() - p.stat().st_mtime) / 3600 < max_age_hours


# ---------------------------------------------------------------------------
# Pipeline plan
# ---------------------------------------------------------------------------


def build_pipeline_plan() -> tuple[list[PipelineStep], list[str]]:
    """Return the ordered list of runnable steps and informational skip messages."""
    _apply_corpus_profile()

    force = os.getenv("PIPELINE_FORCE", "0") == "1"
    max_age = float(os.getenv("PIPELINE_MAX_PARQUET_AGE_HOURS", "24"))

    steps: list[PipelineStep] = []
    skip_messages: list[str] = []

    def _maybe_add(step: PipelineStep) -> None:
        """Add step, or log a skip message if its parquet output is already current."""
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
            env_overrides={"OUTPUT_PATH": "data/tech_entities_wikidata.parquet"},
            output_parquet="data/tech_entities_wikidata.parquet",
        )
    )
    _maybe_add(
        PipelineStep(
            name="Ingest Stack Overflow Survey",
            script="pipeline/src/ingest_so.py",
            env_overrides={"OUTPUT_PATH": "data/survey_signals.parquet"},
            output_parquet="data/survey_signals.parquet",
        )
    )
    _maybe_add(
        PipelineStep(
            name="Ingest Deps.dev",
            script="pipeline/src/ingest_deps.py",
            env_overrides={"OUTPUT_PATH": "data/package_metadata.parquet"},
            output_parquet="data/package_metadata.parquet",
        )
    )

    if os.getenv("PIPELINE_SKIP_GH_ARCHIVE", "0") == "1":
        skip_messages.append("PIPELINE_SKIP_GH_ARCHIVE=1 — skipping GH Archive ingest.")
    else:
        _maybe_add(
            PipelineStep(
                name="Ingest GH Archive",
                script="pipeline/src/ingest_gh_archive.py",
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
                env_overrides={
                    "OUTPUT_PATH": "data/discussion_signals.parquet",
                    "MAX_ROWS": os.getenv("PIPELINE_HN_MAX_ROWS", "100000"),
                },
                output_parquet="data/discussion_signals.parquet",
            )
        )
    else:
        skip_messages.append("HF_TOKEN not set — skipping HuggingFace-backed ingests.")

    # ---- Stage 2: Entity resolution ----------------------------------------

    _maybe_add(
        PipelineStep(
            name="Resolve Canonical Entities",
            script="pipeline/src/resolve_entities.py",
            env_overrides={
                "ENTITY_SNAPSHOT_PATH": "data/entity_snapshot.parquet",
                "ENTITY_ALIAS_PATH": "data/entity_aliases.parquet",
                "ENTITY_AUDIT_PATH": "data/entity_resolution_pairs.parquet",
            },
            output_parquet="data/entity_snapshot.parquet",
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

    steps.append(
        PipelineStep(
            name="Load Postgres",
            script="pipeline/src/load_postgres.py",
            env_overrides=load_env,
        )
    )

    # Stage 4: offline feature computation.
    # run_feature_jobs.py skips when the snapshot version already exists.
    steps.append(
        PipelineStep(
            name="Run Feature Jobs",
            script="pipeline/src/run_feature_jobs.py",
            env_overrides={"DATABASE_URL": db_url},
        )
    )

    # Stage 5: MeiliSearch index.
    # build_search_index.py skips when doc count == entity count.
    meili_env: dict[str, str] = {"DATABASE_URL": db_url}
    for var in ("MEILI_URL", "MEILI_MASTER_KEY"):
        if os.getenv(var):
            meili_env[var] = os.environ[var]

    steps.append(
        PipelineStep(
            name="Build Search Index",
            script="pipeline/src/build_search_index.py",
            env_overrides=meili_env,
        )
    )

    return steps, skip_messages


# ---------------------------------------------------------------------------
# Prefect task / flow
# ---------------------------------------------------------------------------


@task(name="run-batch-step", retries=2, retry_delay_seconds=10)
def run_batch_step(step: PipelineStep) -> None:
    """Run one batch script as a subprocess, streaming output to Prefect logs."""
    logger = get_run_logger()
    env = _cache_environment()
    env.update(step.env_overrides)

    # Forward --force to load_postgres when PIPELINE_FORCE was set.
    if step.script == "pipeline/src/load_postgres.py" and env.pop(
        "_PIPELINE_FORCE_LOAD", None
    ):
        command = [sys.executable, "-u", str(ROOT_DIR / step.script), "--force"]
    else:
        command = [sys.executable, "-u", str(ROOT_DIR / step.script)]

    logger.info("Starting  : %s", step.name)
    logger.info("Command   : %s", shlex.join(command))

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
    if returncode != 0:
        raise RuntimeError(f"{step.name} failed with exit code {returncode}")

    logger.info("Finished  : %s", step.name)


@flow(name="techpulse-batch-pipeline")
def techpulse_batch_pipeline() -> None:
    """Run the full TechPulse pipeline end-to-end with Prefect-managed retries.

    Stages:
      1. Ingest       — fetch raw signals → parquet (skipped if parquet is current)
      2. Resolve      — entity resolution → entity_snapshot.parquet
      3. Load Postgres— upsert snapshot → technology table (skipped if row count matches)
      4. Feature jobs — graph + trend features (skipped if snapshot already registered)
      5. Search index — MeiliSearch index (skipped if doc count matches)
    """
    logger = get_run_logger()
    steps, skip_messages = build_pipeline_plan()

    logger.info("=== TechPulse Batch Pipeline ===")
    logger.info("Corpus profile   : %s", os.getenv("TECHPULSE_CORPUS_PROFILE", "(none)"))
    logger.info("Cache root       : %s", _cache_environment()["TECHPULSE_CACHE_ROOT"])
    logger.info("PIPELINE_FORCE   : %s", os.getenv("PIPELINE_FORCE", "0"))
    logger.info("Parquet max age  : %s h", os.getenv("PIPELINE_MAX_PARQUET_AGE_HOURS", "24"))

    for msg in skip_messages:
        logger.info("SKIP: %s", msg)

    logger.info("%d steps scheduled", len(steps))

    for step in steps:
        run_batch_step(step)

    logger.info("=== Pipeline complete ===")


if __name__ == "__main__":
    techpulse_batch_pipeline()

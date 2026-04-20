#!/usr/bin/env python3
"""Prefect orchestration for the TechPulse batch ETL."""

from __future__ import annotations

import os
import shlex
import subprocess
import sys
from dataclasses import dataclass
from pathlib import Path

from prefect import flow, get_run_logger, task

ROOT_DIR = Path(__file__).resolve().parents[2]

# ---------------------------------------------------------------------------
# Corpus profiles — preset ingestion limits keyed by TECHPULSE_CORPUS_PROFILE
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
        "PIPELINE_GITHUB_MAX_ROWS": "0",  # 0 = unlimited
        "PIPELINE_HN_MAX_ROWS": "0",
        "PIPELINE_WIKIDATA_LIMIT": "50000",
    },
}
DEFAULT_CACHE_ROOT = Path.home() / ".cache" / "techpulse"
DEFAULT_UV_CACHE_DIR = Path.home() / ".cache" / "uv"
DEFAULT_HF_HOME = Path.home() / ".cache" / "huggingface"


@dataclass(frozen=True)
class PipelineStep:
    """One executable batch step in the Prefect DAG."""

    name: str
    script: str
    env_overrides: dict[str, str]


def _cache_environment() -> dict[str, str]:
    """Build cache-related environment variables with persistent defaults."""
    env = os.environ.copy()

    env.setdefault("TECHPULSE_CACHE_ROOT", str(DEFAULT_CACHE_ROOT))
    env.setdefault("UV_CACHE_DIR", str(DEFAULT_UV_CACHE_DIR))
    env.setdefault("HF_HOME", str(DEFAULT_HF_HOME))
    env.setdefault("HF_DATASETS_CACHE", str(Path(env["HF_HOME"]) / "datasets"))
    env.setdefault("HF_HUB_CACHE", str(Path(env["HF_HOME"]) / "hub"))
    env.setdefault("PYTHONUNBUFFERED", "1")

    for key in ("TECHPULSE_CACHE_ROOT", "UV_CACHE_DIR", "HF_HOME", "HF_DATASETS_CACHE", "HF_HUB_CACHE"):
        Path(env[key]).mkdir(parents=True, exist_ok=True)

    return env


def _apply_corpus_profile() -> str | None:
    """Read TECHPULSE_CORPUS_PROFILE and set individual env vars as defaults.

    Explicit env overrides (e.g. PIPELINE_GH_ARCHIVE_MAX_EVENTS) take
    precedence — the profile only fills in values that aren't already set.
    """
    profile_name = os.getenv("TECHPULSE_CORPUS_PROFILE")
    if not profile_name:
        return None
    profile = CORPUS_PROFILES.get(profile_name)
    if profile is None:
        valid = ", ".join(sorted(CORPUS_PROFILES))
        raise ValueError(
            f"Unknown corpus profile '{profile_name}'. Valid profiles: {valid}"
        )
    for key, value in profile.items():
        os.environ.setdefault(key, value)
    return profile_name


def build_pipeline_plan() -> tuple[list[PipelineStep], list[str]]:
    """Return runnable steps and informational skip messages."""
    profile = _apply_corpus_profile()

    steps = [
        PipelineStep(
            name="Ingest Wikidata",
            script="pipeline/src/ingest_wikidata.py",
            env_overrides={"OUTPUT_PATH": "data/tech_entities_wikidata.parquet"},
        ),
        PipelineStep(
            name="Ingest Stack Overflow Survey",
            script="pipeline/src/ingest_so.py",
            env_overrides={"OUTPUT_PATH": "data/survey_signals.parquet"},
        ),
        PipelineStep(
            name="Ingest Deps.dev",
            script="pipeline/src/ingest_deps.py",
            env_overrides={"OUTPUT_PATH": "data/package_metadata.parquet"},
        ),
    ]
    skip_messages: list[str] = []

    if os.getenv("PIPELINE_SKIP_GH_ARCHIVE", "0") == "1":
        skip_messages.append("PIPELINE_SKIP_GH_ARCHIVE=1; skipping GH Archive ingest.")
    else:
        steps.append(
            PipelineStep(
                name="Ingest GH Archive",
                script="pipeline/src/ingest_gh_archive.py",
                env_overrides={
                    "OUTPUT_PATH": "data/gh_archive_events.parquet",
                    "MAX_EVENTS": os.getenv("PIPELINE_GH_ARCHIVE_MAX_EVENTS", "20000"),
                },
            )
        )

    if os.getenv("PIPELINE_SKIP_HF", "0") == "1":
        skip_messages.append("PIPELINE_SKIP_HF=1; skipping HuggingFace-backed ingests.")
    elif os.getenv("HF_TOKEN"):
        steps.extend(
            [
                PipelineStep(
                    name="Ingest GitHub Dataset",
                    script="pipeline/src/ingest_github.py",
                    env_overrides={
                        "OUTPUT_PATH": "data/technologies.parquet",
                        "MAX_ROWS": os.getenv("PIPELINE_GITHUB_MAX_ROWS", "500000"),
                    },
                ),
                PipelineStep(
                    name="Ingest Hacker News Dataset",
                    script="pipeline/src/ingest_hn.py",
                    env_overrides={
                        "OUTPUT_PATH": "data/discussion_signals.parquet",
                        "MAX_ROWS": os.getenv("PIPELINE_HN_MAX_ROWS", "100000"),
                    },
                ),
            ]
        )
    else:
        skip_messages.append("HF_TOKEN is not set; skipping HuggingFace-backed ingests.")

    steps.append(
        PipelineStep(
            name="Resolve Canonical Entities",
            script="pipeline/src/resolve_entities.py",
            env_overrides={
                "ENTITY_SNAPSHOT_PATH": "data/entity_snapshot.parquet",
                "ENTITY_ALIAS_PATH": "data/entity_aliases.parquet",
                "ENTITY_AUDIT_PATH": "data/entity_resolution_pairs.parquet",
            },
        )
    )

    return steps, skip_messages


@task(name="run-batch-step", retries=2, retry_delay_seconds=10)
def run_batch_step(step: PipelineStep) -> None:
    """Run one batch script and stream its output into Prefect logs."""
    logger = get_run_logger()
    env = _cache_environment()
    env.update(step.env_overrides)

    command = [sys.executable, "-u", str(ROOT_DIR / step.script)]
    logger.info("Starting %s", step.name)
    logger.info("Command: %s", shlex.join(command))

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

    logger.info("Finished %s", step.name)


@flow(name="techpulse-batch-pipeline")
def techpulse_batch_pipeline() -> None:
    """Run the TechPulse ingestion pipeline with Prefect-managed retries."""
    logger = get_run_logger()
    steps, skip_messages = build_pipeline_plan()

    logger.info("Starting TechPulse batch ingestion")
    logger.info("Corpus profile: %s", os.getenv("TECHPULSE_CORPUS_PROFILE", "(none)"))
    logger.info("Cache root: %s", _cache_environment()["TECHPULSE_CACHE_ROOT"])
    for message in skip_messages:
        logger.info("%s", message)

    for step in steps:
        run_batch_step(step)

    logger.info("TechPulse batch ingestion complete")


if __name__ == "__main__":
    techpulse_batch_pipeline()

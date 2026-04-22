"""Unit tests for prefect_pipeline.py — stage filter + cache mirroring.

No Prefect runtime, no subprocess execution. Tests drive the pure-Python helpers:
  - _resolve_active_stages
  - build_pipeline_plan (stage filter)
  - _mirror_to_cache / _cached_parquet_path
"""

from __future__ import annotations

import json
import os
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

import prefect_pipeline as pp


@pytest.fixture
def clean_env(monkeypatch):
    """Wipe pipeline env vars so each test starts from a known state."""
    for key in (
        "PIPELINE_STAGES",
        "PIPELINE_RUN_SPEC_JSON",
        "PIPELINE_FORCE",
        "PIPELINE_MAX_PARQUET_AGE_HOURS",
        "TECHPULSE_CORPUS_PROFILE",
        "PIPELINE_SKIP_GH_ARCHIVE",
        "PIPELINE_SKIP_HF",
        "PIPELINE_SKIP_HN_LIVE",
        "HN_LIVE_SOURCE",
        "HN_LIVE_WINDOW_DAYS",
        "PIPELINE_WIKIDATA_LIMIT",
        "PIPELINE_GH_ARCHIVE_MAX_EVENTS",
        "PIPELINE_GITHUB_MAX_ROWS",
        "PIPELINE_HN_MAX_ROWS",
        "HF_TOKEN",
        "DATABASE_URL",
    ):
        monkeypatch.delenv(key, raising=False)
    yield


class TestCorpusProfileParity:
    """The python CORPUS_PROFILES dict and the admin-service preset YAML
    files must carry identical source-limit values.  A drift (python says
    2M GitHub rows, YAML says 1M) silently caps homelab_full CI runs at the
    YAML value because admin-service ships PIPELINE_RUN_SPEC_JSON which
    wins over the python-default fallback.

    This test parses both files and asserts they match for every source
    limit the pipeline respects.
    """

    def _load_yaml(self, name: str) -> dict:
        import yaml
        repo_root = Path(__file__).resolve().parents[2]
        path = (
            repo_root
            / "services"
            / "admin-service"
            / "src"
            / "main"
            / "resources"
            / "presets"
            / f"{name}.yaml"
        )
        with open(path) as f:
            return yaml.safe_load(f)

    def _assert_parity(self, profile_name: str):
        yaml_spec = self._load_yaml(profile_name)["sources"]
        py_env = pp.CORPUS_PROFILES[profile_name]

        assert int(py_env["PIPELINE_WIKIDATA_LIMIT"]) == yaml_spec["wikidata"]["maxRows"]
        assert int(py_env["PIPELINE_GH_ARCHIVE_MAX_EVENTS"]) == yaml_spec["gh_archive"]["maxEvents"]
        assert int(py_env["PIPELINE_GITHUB_MAX_ROWS"]) == yaml_spec["github_hf"]["maxRows"]
        assert int(py_env["PIPELINE_HN_MAX_ROWS"]) == yaml_spec["hn_hf"]["maxRows"]

    def test_homelab_small_parity(self):
        self._assert_parity("homelab_small")

    def test_homelab_full_parity(self):
        self._assert_parity("homelab_full")


class TestResolveActiveStages:
    def test_empty_returns_all(self, clean_env):
        assert pp._resolve_active_stages() == set(pp.KNOWN_STAGES)

    def test_csv_subset(self, clean_env, monkeypatch):
        monkeypatch.setenv("PIPELINE_STAGES", "load,features,index")
        assert pp._resolve_active_stages() == {"load", "features", "index"}

    def test_whitespace_tolerated(self, clean_env, monkeypatch):
        monkeypatch.setenv("PIPELINE_STAGES", " load , features ")
        assert pp._resolve_active_stages() == {"load", "features"}

    def test_single_stage(self, clean_env, monkeypatch):
        monkeypatch.setenv("PIPELINE_STAGES", "index")
        assert pp._resolve_active_stages() == {"index"}

    def test_unknown_stage_raises(self, clean_env, monkeypatch):
        monkeypatch.setenv("PIPELINE_STAGES", "load,fake_stage")
        with pytest.raises(ValueError, match="fake_stage"):
            pp._resolve_active_stages()


class TestBuildPipelinePlanStageFilter:
    """Verify that stage filtering drops the right steps and keeps ordering."""

    def test_default_runs_all_stages(self, clean_env, monkeypatch):
        # Skip HF / GH archive so the plan doesn't depend on HF_TOKEN in CI
        monkeypatch.setenv("PIPELINE_SKIP_HF", "1")
        monkeypatch.setenv("PIPELINE_SKIP_GH_ARCHIVE", "1")
        monkeypatch.setenv("PIPELINE_FORCE", "1")  # bypass parquet-age skip
        steps, _ = pp.build_pipeline_plan()
        stages_present = {s.stage for s in steps}
        # All KNOWN_STAGES except 'ingest' (GH+HF are skipped but wikidata/so/deps remain)
        # and 'resolve' edge extraction all run.
        assert "ingest" in stages_present
        assert "resolve" in stages_present
        assert "load" in stages_present
        assert "features" in stages_present
        assert "index" in stages_present

    def test_load_features_index_only(self, clean_env, monkeypatch):
        monkeypatch.setenv("PIPELINE_SKIP_HF", "1")
        monkeypatch.setenv("PIPELINE_SKIP_GH_ARCHIVE", "1")
        monkeypatch.setenv("PIPELINE_FORCE", "1")
        monkeypatch.setenv("PIPELINE_STAGES", "load,features,index")
        steps, skip_messages = pp.build_pipeline_plan()
        stages_present = {s.stage for s in steps}
        assert stages_present == {"load", "features", "index"}
        # Ingest + resolve step names appear in skip messages
        joined = "\n".join(skip_messages)
        assert "Ingest Wikidata" in joined
        assert "Resolve Canonical Entities" in joined

    def test_index_only(self, clean_env, monkeypatch):
        monkeypatch.setenv("PIPELINE_SKIP_HF", "1")
        monkeypatch.setenv("PIPELINE_SKIP_GH_ARCHIVE", "1")
        monkeypatch.setenv("PIPELINE_FORCE", "1")
        monkeypatch.setenv("PIPELINE_STAGES", "index")
        steps, _ = pp.build_pipeline_plan()
        assert [s.name for s in steps] == ["Build Search Index"]

    def test_hn_live_included_by_default(self, clean_env, monkeypatch):
        """Stream B2 wired up: Ingest Hacker News Live is in the default plan,
        parallel with the HF HN ingest (disjoint output dirs)."""
        # Don't skip HF so we get the 'Ingest Hacker News Dataset' step too;
        # both should be present.
        monkeypatch.setenv("HF_TOKEN", "t")
        monkeypatch.setenv("PIPELINE_SKIP_GH_ARCHIVE", "1")
        monkeypatch.setenv("PIPELINE_FORCE", "1")
        steps, _ = pp.build_pipeline_plan()
        names = {s.name for s in steps}
        assert "Ingest Hacker News Live" in names
        assert "Ingest Hacker News Dataset" in names
        # Both land in the ingest stage.
        live = next(s for s in steps if s.name == "Ingest Hacker News Live")
        assert live.stage == "ingest"
        assert live.output_parquet == "data/discussion_signals_live.parquet"

    def test_hn_live_skippable_via_env(self, clean_env, monkeypatch):
        """PIPELINE_SKIP_HN_LIVE=1 drops the live HN step; leaves HF HN alone."""
        monkeypatch.setenv("HF_TOKEN", "t")
        monkeypatch.setenv("PIPELINE_SKIP_GH_ARCHIVE", "1")
        monkeypatch.setenv("PIPELINE_SKIP_HN_LIVE", "1")
        monkeypatch.setenv("PIPELINE_FORCE", "1")
        steps, skip_messages = pp.build_pipeline_plan()
        names = {s.name for s in steps}
        assert "Ingest Hacker News Live" not in names
        assert any("PIPELINE_SKIP_HN_LIVE" in m for m in skip_messages)

    def test_stages_json_from_run_spec(self, clean_env, monkeypatch):
        spec = {
            "runType": "batch-etl",
            "stages": ["load", "features"],
            "sources": {},
            "force": True,
        }
        monkeypatch.setenv("PIPELINE_SKIP_HF", "1")
        monkeypatch.setenv("PIPELINE_SKIP_GH_ARCHIVE", "1")
        monkeypatch.setenv("PIPELINE_RUN_SPEC_JSON", json.dumps(spec))
        steps, _ = pp.build_pipeline_plan()
        stages_present = {s.stage for s in steps}
        assert stages_present == {"load", "features"}


class TestCacheMirror:
    def test_mirror_copies_to_cache(self, clean_env, monkeypatch, tmp_path):
        # Redirect ROOT_DIR and TECHPULSE_CACHE_ROOT into tmp_path
        workspace = tmp_path / "workspace"
        cache = tmp_path / "cache"
        (workspace / "data").mkdir(parents=True)
        monkeypatch.setattr(pp, "ROOT_DIR", workspace)
        monkeypatch.setenv("TECHPULSE_CACHE_ROOT", str(cache))

        src = workspace / "data" / "sample.parquet"
        src.write_bytes(b"\x00\x01\x02parquet-bytes")

        dest = pp._mirror_to_cache("data/sample.parquet")
        assert dest is not None
        # With no profile set, cache scopes under 'default' so legacy flat
        # caches don't leak across profiles.
        assert dest == cache / "parquet" / "default" / "sample.parquet"
        assert dest.read_bytes() == b"\x00\x01\x02parquet-bytes"

    def test_mirror_scoped_by_corpus_profile(self, clean_env, monkeypatch, tmp_path):
        workspace = tmp_path / "workspace"
        cache = tmp_path / "cache"
        (workspace / "data").mkdir(parents=True)
        monkeypatch.setattr(pp, "ROOT_DIR", workspace)
        monkeypatch.setenv("TECHPULSE_CACHE_ROOT", str(cache))
        monkeypatch.setenv("TECHPULSE_CORPUS_PROFILE", "homelab_small")

        (workspace / "data" / "sample.parquet").write_bytes(b"small")
        dest = pp._mirror_to_cache("data/sample.parquet")
        assert dest == cache / "parquet" / "homelab_small" / "sample.parquet"

    def test_different_profiles_do_not_share_cache(self, clean_env, monkeypatch, tmp_path):
        workspace = tmp_path / "workspace"
        cache = tmp_path / "cache"
        (workspace / "data").mkdir(parents=True)
        monkeypatch.setattr(pp, "ROOT_DIR", workspace)
        monkeypatch.setenv("TECHPULSE_CACHE_ROOT", str(cache))

        # First run as 'smoke' caches one payload
        monkeypatch.setenv("TECHPULSE_CORPUS_PROFILE", "smoke")
        (workspace / "data" / "sample.parquet").write_bytes(b"smoke-data")
        pp._mirror_to_cache("data/sample.parquet")

        # Second run as 'homelab_full' must not see the smoke cache
        monkeypatch.setenv("TECHPULSE_CORPUS_PROFILE", "homelab_full")
        (workspace / "data" / "sample.parquet").unlink()
        # _parquet_is_current must NOT restore the smoke-scoped file
        assert not pp._parquet_is_current("data/sample.parquet", max_age_hours=24)

    def test_mirror_returns_none_without_cache(self, clean_env, monkeypatch, tmp_path):
        workspace = tmp_path / "workspace"
        (workspace / "data").mkdir(parents=True)
        (workspace / "data" / "sample.parquet").write_bytes(b"x")
        monkeypatch.setattr(pp, "ROOT_DIR", workspace)
        monkeypatch.delenv("TECHPULSE_CACHE_ROOT", raising=False)
        assert pp._mirror_to_cache("data/sample.parquet") is None

    def test_mirror_returns_none_when_source_missing(self, clean_env, monkeypatch, tmp_path):
        monkeypatch.setattr(pp, "ROOT_DIR", tmp_path)
        monkeypatch.setenv("TECHPULSE_CACHE_ROOT", str(tmp_path / "cache"))
        assert pp._mirror_to_cache("data/does-not-exist.parquet") is None

    def test_round_trip_via_parquet_is_current(self, clean_env, monkeypatch, tmp_path):
        """Write to workspace → mirror to cache → wipe workspace → verify restore."""
        workspace = tmp_path / "workspace"
        cache = tmp_path / "cache"
        (workspace / "data").mkdir(parents=True)
        monkeypatch.setattr(pp, "ROOT_DIR", workspace)
        monkeypatch.setenv("TECHPULSE_CACHE_ROOT", str(cache))

        src = workspace / "data" / "sample.parquet"
        src.write_bytes(b"payload")
        pp._mirror_to_cache("data/sample.parquet")

        # Simulate runner cleanup — delete the workspace copy
        src.unlink()
        assert not src.exists()

        # _parquet_is_current should find the cached copy and restore it
        assert pp._parquet_is_current("data/sample.parquet", max_age_hours=24)
        assert src.exists()
        assert src.read_bytes() == b"payload"


class TestPartitionedDirectoryCache:
    """HN slice-and-flush writes a directory of part-*.parquet. The cache
    helpers must treat a directory as first-class — copy/restore via
    copytree, check freshness against part mtimes, count rows via glob."""

    def _write_parts(self, dir_path, part_payloads):
        dir_path.mkdir(parents=True, exist_ok=True)
        for i, payload in enumerate(part_payloads):
            (dir_path / f"part-{i:04d}.parquet").write_bytes(payload)

    def test_mirror_directory_to_cache(self, clean_env, monkeypatch, tmp_path):
        workspace = tmp_path / "workspace"
        cache = tmp_path / "cache"
        (workspace / "data").mkdir(parents=True)
        monkeypatch.setattr(pp, "ROOT_DIR", workspace)
        monkeypatch.setenv("TECHPULSE_CACHE_ROOT", str(cache))

        src_dir = workspace / "data" / "discussion_signals.parquet"
        self._write_parts(src_dir, [b"chunk-0", b"chunk-1"])

        dest = pp._mirror_to_cache("data/discussion_signals.parquet")
        assert dest is not None
        assert dest.is_dir()
        assert (dest / "part-0000.parquet").read_bytes() == b"chunk-0"
        assert (dest / "part-0001.parquet").read_bytes() == b"chunk-1"

    def test_parquet_is_current_directory_round_trip(
        self, clean_env, monkeypatch, tmp_path
    ):
        workspace = tmp_path / "workspace"
        cache = tmp_path / "cache"
        (workspace / "data").mkdir(parents=True)
        monkeypatch.setattr(pp, "ROOT_DIR", workspace)
        monkeypatch.setenv("TECHPULSE_CACHE_ROOT", str(cache))

        src_dir = workspace / "data" / "discussion_signals.parquet"
        self._write_parts(src_dir, [b"a", b"b", b"c"])
        pp._mirror_to_cache("data/discussion_signals.parquet")

        # Simulate runner cleanup — remove workspace copy entirely.
        import shutil
        shutil.rmtree(src_dir)
        assert not src_dir.exists()

        # _parquet_is_current should copytree the cached directory back.
        assert pp._parquet_is_current(
            "data/discussion_signals.parquet", max_age_hours=24
        )
        assert src_dir.is_dir()
        assert {p.name for p in src_dir.glob("part-*.parquet")} == {
            "part-0000.parquet",
            "part-0001.parquet",
            "part-0002.parquet",
        }

    def test_empty_directory_not_current(self, clean_env, monkeypatch, tmp_path):
        workspace = tmp_path / "workspace"
        monkeypatch.setattr(pp, "ROOT_DIR", workspace)
        monkeypatch.delenv("TECHPULSE_CACHE_ROOT", raising=False)

        empty = workspace / "data" / "discussion_signals.parquet"
        empty.mkdir(parents=True)
        assert (
            pp._parquet_is_current(
                "data/discussion_signals.parquet", max_age_hours=24
            )
            is False
        )

    def test_count_parquet_rows_directory(self, monkeypatch, tmp_path):
        import polars as pl

        monkeypatch.setattr(pp, "ROOT_DIR", tmp_path)
        out = tmp_path / "data" / "discussion_signals.parquet"
        out.mkdir(parents=True)
        pl.DataFrame({"x": [1, 2]}).write_parquet(out / "part-0000.parquet")
        pl.DataFrame({"x": [3, 4, 5]}).write_parquet(out / "part-0001.parquet")

        rows, size = pp._count_parquet_rows("data/discussion_signals.parquet")
        assert rows == 5
        assert size > 0

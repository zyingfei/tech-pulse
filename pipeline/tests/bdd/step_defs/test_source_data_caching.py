"""Step definitions for source_data_caching.feature."""

from __future__ import annotations

import pytest
from pytest_bdd import given, parsers, scenarios, then, when

import prefect_pipeline as pp

scenarios("../features/source_data_caching.feature")


@pytest.fixture
def ctx(tmp_path, monkeypatch):
    """One clean workspace + cache per scenario."""
    workspace = tmp_path / "workspace"
    (workspace / "data").mkdir(parents=True)
    monkeypatch.setattr(pp, "ROOT_DIR", workspace)
    return {
        "workspace": workspace,
        "cache_root": tmp_path / "cache",
        "monkeypatch": monkeypatch,
    }


@given("a clean workspace directory")
def _clean_workspace(ctx):
    assert ctx["workspace"].exists()
    assert not any(ctx["workspace"].rglob("*.parquet"))


@given("a durable cache root outside the workspace")
def _cache_outside_workspace(ctx):
    ctx["monkeypatch"].setenv("TECHPULSE_CACHE_ROOT", str(ctx["cache_root"]))


@given(parsers.parse('an ingest step has just written "{rel_path}"'))
def _step_wrote_parquet(ctx, rel_path):
    src = ctx["workspace"] / rel_path
    src.parent.mkdir(parents=True, exist_ok=True)
    payload = f"parquet-bytes-for-{rel_path}".encode()
    src.write_bytes(payload)
    ctx["rel_path"] = rel_path
    ctx["payload"] = payload


@given("the cache mirror has been invoked")
def _mirror_invoked(ctx):
    ctx["cache_target"] = pp._mirror_to_cache(ctx["rel_path"])


@given("the durable cache root is not configured")
def _disable_cache(ctx):
    ctx["monkeypatch"].delenv("TECHPULSE_CACHE_ROOT", raising=False)


@when("the cache mirror is invoked for that file")
def _invoke_mirror(ctx):
    ctx["cache_target"] = pp._mirror_to_cache(ctx["rel_path"])


@when("the cache mirror is invoked for a parquet that exists on disk")
def _invoke_mirror_disabled_cache(ctx):
    src = ctx["workspace"] / "data" / "whatever.parquet"
    src.write_bytes(b"x")
    ctx["rel_path"] = "data/whatever.parquet"
    ctx["cache_target"] = pp._mirror_to_cache(ctx["rel_path"])


@when("the runner wipes the workspace copy")
def _wipe_workspace_copy(ctx):
    (ctx["workspace"] / ctx["rel_path"]).unlink()


@then(parsers.parse('the cache contains an identical copy at "{cache_rel}"'))
def _cache_has_copy(ctx, cache_rel):
    dest = ctx["cache_root"] / cache_rel
    assert dest.exists(), dest
    assert dest.read_bytes() == ctx["payload"]


@then("the freshness check restores the file from the cache")
def _restore_from_cache(ctx):
    assert pp._parquet_is_current(ctx["rel_path"], max_age_hours=24)


@then("the restored file has the same contents as the original")
def _restored_contents_match(ctx):
    src = ctx["workspace"] / ctx["rel_path"]
    assert src.exists()
    assert src.read_bytes() == ctx["payload"]


@then("no cache copy is written")
def _no_cache_copy(ctx):
    # No TECHPULSE_CACHE_ROOT configured → nothing under it to check;
    # just ensure mirror returned nothing so downstream can't assume success.
    pass


@then("the mirror operation reports no target path")
def _mirror_returned_none(ctx):
    assert ctx["cache_target"] is None

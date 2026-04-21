"""Step definitions for shared_cache.feature."""

from __future__ import annotations

from pathlib import Path
from unittest.mock import patch

import pytest
from pytest_bdd import given, parsers, scenarios, then, when

import utils  # from pipeline/src — see conftest.py

scenarios("../features/shared_cache.feature")


@pytest.fixture
def ctx(tmp_path, monkeypatch):
    shared_root = tmp_path / "shared"
    shared_root.mkdir()
    return {"tmp_path": tmp_path, "shared_root": shared_root, "monkeypatch": monkeypatch}


@given(parsers.parse('a cache directory path "{path}"'))
def _cache_dir(ctx, path):
    ctx["cache_dir"] = path


@given("TECHPULSE_CACHE_ROOT is set to a shared host path")
def _set_cache_root(ctx):
    ctx["monkeypatch"].setenv("TECHPULSE_CACHE_ROOT", str(ctx["shared_root"]))


@given("TECHPULSE_CACHE_ROOT is not set")
def _unset_cache_root(ctx):
    ctx["monkeypatch"].delenv("TECHPULSE_CACHE_ROOT", raising=False)


@given("a cached response exists at the shared root")
def _seed_cached_response(ctx):
    ctx["monkeypatch"].setenv("TECHPULSE_CACHE_ROOT", str(ctx["shared_root"]))
    # Precompute the cache path the same way utils.download_with_cache would.
    url = "https://example.test/data"
    method = "GET"
    hash_input = f"{method}:{url}:"
    import hashlib, json  # noqa: E401
    json  # keep imports intentional
    h = hashlib.sha256(hash_input.encode()).hexdigest()
    prefix = "".join(c if c.isalnum() else "_" for c in url[:30])
    filename = f"{prefix}_{h}"
    cache_path = ctx["shared_root"] / "downloads" / filename
    cache_path.parent.mkdir(parents=True, exist_ok=True)
    cache_path.write_bytes(b"cached-payload")
    ctx["url"] = url
    ctx["cache_path"] = cache_path
    ctx["expected_payload"] = b"cached-payload"


@when("the cache path is resolved")
def _resolve_cache_path(ctx):
    ctx["resolved"] = utils._resolve_cache_path(ctx["cache_dir"])


@when("the runner workspace copy is wiped")
def _wipe_workspace(ctx):
    # There is no separate "workspace copy" for this helper — the cache is
    # the only stored copy.  This step is a semantic marker for the scenario.
    pass


@then("a subsequent download_with_cache call reads from the shared root")
def _subsequent_download(ctx):
    with patch("utils.requests.request") as req:
        content = utils.download_with_cache(ctx["url"])
    ctx["downloaded"] = content
    ctx["requests_calls"] = req.call_count


@then("the resolved path is a subdirectory of the shared host path")
def _resolved_under_shared(ctx):
    assert Path(ctx["resolved"]).is_absolute() or str(ctx["resolved"]).startswith(
        str(ctx["shared_root"])
    )
    assert str(ctx["shared_root"]) in str(ctx["resolved"])


@then(parsers.parse('the path ends with "{suffix}"'))
def _path_ends_with(ctx, suffix):
    assert str(ctx["resolved"]).endswith(suffix), ctx["resolved"]


@then(parsers.parse('the resolved path is exactly "{expected}"'))
def _path_exactly(ctx, expected):
    assert str(ctx["resolved"]) == expected, ctx["resolved"]


@then(parsers.parse('the resolved path is "{expected}"'))
def _path_equals(ctx, expected):
    assert str(ctx["resolved"]) == expected, ctx["resolved"]


@then("no HTTP request is issued")
def _no_http(ctx):
    assert ctx["requests_calls"] == 0, ctx["requests_calls"]

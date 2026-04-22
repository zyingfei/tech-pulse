"""Step definitions for partial_stage_trigger.feature."""

from __future__ import annotations

import json

import pytest
from pytest_bdd import given, parsers, scenarios, then, when

import prefect_pipeline as pp

# Bind all scenarios from the feature file into this test module.
scenarios("../features/partial_stage_trigger.feature")


# ---------------------------------------------------------------------------
# Shared context — a plain dict carried between steps via a fixture
# ---------------------------------------------------------------------------


@pytest.fixture
def ctx():
    return {}


@pytest.fixture(autouse=True)
def _clean_pipeline_env(monkeypatch):
    """Every scenario gets a clean set of pipeline env vars."""
    for key in (
        "PIPELINE_STAGES",
        "PIPELINE_RUN_SPEC_JSON",
        "PIPELINE_FORCE",
        "PIPELINE_MAX_PARQUET_AGE_HOURS",
        "TECHPULSE_CORPUS_PROFILE",
        "PIPELINE_SKIP_GH_ARCHIVE",
        "PIPELINE_SKIP_HF",
        "HF_TOKEN",
        "DATABASE_URL",
    ):
        monkeypatch.delenv(key, raising=False)
    yield


# ---------------------------------------------------------------------------
# Background steps
# ---------------------------------------------------------------------------


@given("the ingest, resolve, load, features and index stages are all valid")
def _stages_are_valid():
    required_stages = {"ingest", "resolve", "load", "features", "index"}
    assert required_stages.issubset(set(pp.KNOWN_STAGES))


@given("HuggingFace-backed sources are disabled for this scenario")
def _disable_hf(monkeypatch):
    monkeypatch.setenv("PIPELINE_SKIP_HF", "1")
    monkeypatch.setenv("PIPELINE_SKIP_GH_ARCHIVE", "1")


@given("the parquet-freshness gate is bypassed")
def _force_bypass(monkeypatch):
    monkeypatch.setenv("PIPELINE_FORCE", "1")


# ---------------------------------------------------------------------------
# When steps
# ---------------------------------------------------------------------------


@when("I build the pipeline plan with no stage filter")
def _build_plan_default(ctx):
    steps, skip_messages = pp.build_pipeline_plan()
    ctx["steps"] = steps
    ctx["skip_messages"] = skip_messages


@when(parsers.parse('I build the pipeline plan with stages "{csv}"'))
def _build_plan_with_stages(ctx, monkeypatch, csv):
    monkeypatch.setenv("PIPELINE_STAGES", csv)
    try:
        steps, skip_messages = pp.build_pipeline_plan()
    except ValueError as exc:
        ctx["error"] = exc
        return
    ctx["steps"] = steps
    ctx["skip_messages"] = skip_messages


@when(parsers.parse('I build the pipeline plan from a run spec with stages "{csv}"'))
def _build_plan_from_spec(ctx, monkeypatch, csv):
    spec = {
        "runType": "batch-etl",
        "stages": [s.strip() for s in csv.split(",")],
        "sources": {},
        "force": True,
    }
    monkeypatch.setenv("PIPELINE_RUN_SPEC_JSON", json.dumps(spec))
    steps, skip_messages = pp.build_pipeline_plan()
    ctx["steps"] = steps
    ctx["skip_messages"] = skip_messages


# ---------------------------------------------------------------------------
# Then steps
# ---------------------------------------------------------------------------


@then("the plan contains steps for every stage")
def _plan_has_every_stage(ctx):
    stages_present = {s.stage for s in ctx["steps"]}
    required_default_stages = {"ingest", "resolve", "load", "enrich", "features", "index", "verify"}
    assert required_default_stages.issubset(stages_present), stages_present
    assert stages_present.issubset(set(pp.KNOWN_STAGES)), stages_present


@then("no steps are reported as stage-filtered")
def _no_stage_filtered(ctx):
    for msg in ctx["skip_messages"]:
        assert "not in active stages" not in msg, msg


@then(parsers.parse('the plan only contains steps for the "{a}", "{b}" and "{c}" stages'))
def _plan_three_stages(ctx, a, b, c):
    stages_present = {s.stage for s in ctx["steps"]}
    assert stages_present == {a, b, c}, stages_present


@then(parsers.parse('the plan only contains steps for the "{a}" and "{b}" stages'))
def _plan_two_stages(ctx, a, b):
    stages_present = {s.stage for s in ctx["steps"]}
    assert stages_present == {a, b}, stages_present


@then(parsers.parse('the skipped-steps log mentions "{needle}"'))
def _skip_log_mentions(ctx, needle):
    joined = "\n".join(ctx["skip_messages"])
    assert needle in joined, f"{needle!r} not in:\n{joined}"


@then("the plan contains exactly one step")
def _plan_has_one_step(ctx):
    assert len(ctx["steps"]) == 1, [s.name for s in ctx["steps"]]


@then(parsers.parse('that step is the "{name}" step'))
def _plan_step_name(ctx, name):
    assert ctx["steps"][0].name == name


@then("a ValueError is raised mentioning the bad stage name")
def _value_error_raised(ctx):
    err = ctx.get("error")
    assert isinstance(err, ValueError), err
    assert "typo_stage" in str(err)

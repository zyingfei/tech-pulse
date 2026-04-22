"""Step definitions for wikidata_ingestion.feature."""

from __future__ import annotations

import pytest
from pytest_bdd import given, parsers, scenarios, then, when

import ingest_wikidata as iw

scenarios("../features/wikidata_ingestion.feature")


@pytest.fixture
def ctx(monkeypatch):
    return {"monkeypatch": monkeypatch}


# ---------------------------------------------------------------------------
# Given — scenario setup
# ---------------------------------------------------------------------------


@given("the CATEGORIES list", target_fixture="categories")
def _categories():
    return iw.CATEGORIES


@given(parsers.parse('a class_root category {qid} labelled "{label}"'))
def _class_root_category(ctx, qid, label):
    ctx["category"] = iw.Category(qid, "test", label, "class_root")


@given(parsers.parse('a has_use category {qid} labelled "{label}"'))
def _has_use_category(ctx, qid, label):
    ctx["category"] = iw.Category(qid, "test", label, "has_use")


@given(parsers.parse('a category {qid} declared as "{label}"'))
def _declared_category(ctx, qid, label):
    ctx["category"] = iw.Category(qid, "test", label, "class_root")


@given(parsers.parse('Wikidata reports the English label for {qid} as "{actual}"'))
def _actual_label(ctx, qid, actual):
    ctx["monkeypatch"].setattr(iw, "lookup_label", lambda q: actual)


@given("a category that returns zero bindings")
def _zero_bindings(ctx):
    ctx["category"] = iw.Category("Q9143", "test", "programming language", "class_root")
    ctx["monkeypatch"].setattr(iw, "lookup_label", lambda q: "programming language")
    ctx["monkeypatch"].setattr(iw, "_sparql", lambda q: [])


@given(parsers.parse("a category that returns exactly {n:d} bindings for limit {limit:d}"))
def _n_bindings(ctx, n, limit):
    ctx["category"] = iw.Category("Q9143", "test", "programming language", "class_root")
    ctx["monkeypatch"].setattr(iw, "lookup_label", lambda q: "programming language")
    bindings = [
        {"item": {"value": f"http://www.wikidata.org/entity/Q{i}"}}
        for i in range(n)
    ]
    ctx["monkeypatch"].setattr(iw, "_sparql", lambda q: bindings)
    ctx["limit"] = limit


@given(parsers.parse("{count:d} health records with statuses {statuses}"))
def _records_with_statuses(ctx, count, statuses):
    # 'ok and ok and empty' -> ['ok', 'ok', 'empty']
    records = [{"status": s.strip(), "rows_returned": 1} for s in statuses.split(" and ")]
    assert len(records) == count, records
    ctx["records"] = records


# ---------------------------------------------------------------------------
# When
# ---------------------------------------------------------------------------


@when(parsers.parse("I build the SPARQL query with limit {limit:d}"))
def _build_query(ctx, limit):
    ctx["query"] = iw.build_category_query(ctx["category"], limit)


@when("ingestion runs for that category")
def _ingestion_runs(ctx):
    limit = ctx.get("limit", 100)
    # Record every SPARQL call to allow assertions on whether the main query ran
    sparql_calls = []
    original = iw._sparql
    def _record(q):
        sparql_calls.append(q)
        return original(q)
    # If the test already stubbed _sparql, wrap it; otherwise use a no-op
    if hasattr(original, "__wrapped__"):
        pass
    ctx["monkeypatch"].setattr(iw, "_sparql", lambda q: (sparql_calls.append(q) or original(q)) if not isinstance(original, type(lambda: None)) or True else [])

    # Simpler: just track calls via a fresh wrapper
    calls = []
    stub = iw._sparql
    def wrapper(query):
        calls.append(query)
        return stub(query)
    ctx["monkeypatch"].setattr(iw, "_sparql", wrapper)
    ctx["sparql_calls"] = calls

    rows, health = iw.fetch_category(ctx["category"], limit=limit)
    ctx["rows"] = rows
    ctx["health"] = health


@when("the report is summarised")
def _summarise(ctx):
    ctx["summary"] = iw.summarise_health(ctx["records"])


# ---------------------------------------------------------------------------
# Then
# ---------------------------------------------------------------------------


@then("every category has mode 'class_root' or 'has_use'")
def _all_modes_known(categories):
    valid = {"class_root", "has_use"}
    for c in categories:
        assert c.mode in valid, c


@then("no two categories share a QID")
def _no_dup_qids(categories):
    qids = [c.qid for c in categories]
    assert len(qids) == len(set(qids))


@then("both modes are represented")
def _both_modes(categories):
    modes = {c.mode for c in categories}
    assert modes == {"class_root", "has_use"}


@then(parsers.parse('the query contains "{needle}"'))
def _query_contains(ctx, needle):
    assert needle in ctx["query"], ctx["query"]


@then(parsers.parse('the query does not contain "{needle}"'))
def _query_not_contains(ctx, needle):
    assert needle not in ctx["query"], ctx["query"]


@then("the query contains a UNION over P277, P178 and P1324")
def _query_has_union(ctx):
    q = ctx["query"]
    assert "UNION" in q
    assert "wdt:P277" in q and "wdt:P178" in q and "wdt:P1324" in q


@then("the query constrains to software, free software or open-source software")
def _query_has_software_class(ctx):
    q = ctx["query"]
    assert "Q7397" in q and "Q341" in q and "Q1130645" in q


@then("no SPARQL category query is executed")
def _no_category_query(ctx):
    # The mismatch path short-circuits before calling _sparql for the main query.
    # Only label lookups may have been issued (but fetch_category uses lookup_label
    # which is mocked separately).
    assert len(ctx["sparql_calls"]) == 0, ctx["sparql_calls"]


@then(parsers.parse('the health record has status "{status}"'))
def _health_status(ctx, status):
    assert ctx["health"]["status"] == status, ctx["health"]


@then("the health record notes the unexpected label")
def _health_notes_mismatch(ctx):
    assert "Karrharde" in ctx["health"]["note"], ctx["health"]


@then("the health record note suggests raising PIPELINE_WIKIDATA_LIMIT")
def _health_notes_limit(ctx):
    assert "PIPELINE_WIKIDATA_LIMIT" in ctx["health"]["note"], ctx["health"]


@then(parsers.parse("the summary lists {n:d} total categories"))
def _summary_total(ctx, n):
    assert ctx["summary"]["total_categories"] == n


@then(parsers.parse("the summary shows {n:d} categories with status {status}"))
def _summary_status_count(ctx, n, status):
    assert ctx["summary"]["status_counts"].get(status) == n, ctx["summary"]["status_counts"]


@then(parsers.parse("the summary shows {n:d} category with status {status}"))
def _summary_status_count_singular(ctx, n, status):
    assert ctx["summary"]["status_counts"].get(status) == n, ctx["summary"]["status_counts"]


# ---------------------------------------------------------------------------
# Checkpoint scenario
# ---------------------------------------------------------------------------


@given(parsers.parse("a category {qid} has a persisted checkpoint with {n:d} rows"))
def _persisted_checkpoint(ctx, qid, n, tmp_path):
    ctx["monkeypatch"].setattr(iw, "CHECKPOINT_DIR", tmp_path)
    limit = 100
    rows = [
        {
            "wd_id": f"Qtest{i}",
            "display_name": f"tech-{i}",
            "description": "",
            "type": "test",
        }
        for i in range(n)
    ]
    iw.save_checkpoint(qid, limit, rows)
    ctx["category"] = iw.Category(qid, "test", "programming language", "class_root")
    ctx["checkpoint_rows"] = rows
    ctx["checkpoint_limit"] = limit


@when("ingestion runs for that category with a checkpoint")
def _ingest_with_checkpoint(ctx):
    sparql_calls = []
    ctx["monkeypatch"].setattr(iw, "_sparql", lambda q: sparql_calls.append(q) or [])
    ctx["monkeypatch"].setattr(iw, "lookup_label", lambda q: "programming language")
    rows, health = iw.fetch_category_with_checkpoint(
        ctx["category"], limit=ctx["checkpoint_limit"]
    )
    ctx["rows"] = rows
    ctx["health"] = health
    ctx["sparql_calls"] = sparql_calls


@then("no SPARQL call is issued")
def _no_sparql_issued(ctx):
    assert ctx["sparql_calls"] == [], ctx["sparql_calls"]


@then("the resumed rows come from the checkpoint")
def _resumed_rows(ctx):
    assert len(ctx["rows"]) == len(ctx["checkpoint_rows"])
    assert {r["wd_id"] for r in ctx["rows"]} == {r["wd_id"] for r in ctx["checkpoint_rows"]}

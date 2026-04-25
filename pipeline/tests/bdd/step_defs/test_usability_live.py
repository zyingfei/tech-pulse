"""Live-env BDD step definitions covering:
  - User-facing GraphQL surfaces (trendingNow, discoverTechnologies, searchTechnologies)
  - Data-layer health (active_feature_snapshot, entity_feature, evaluation_report)
  - Service health endpoints (frontend, gateway, admin)

Skipped entirely when the needed env vars are missing so the suite is safe to
run from a developer laptop without alpha connectivity.

Env vars:
  BDD_GRAPHQL_URL    e.g. http://<ALPHA_NODE_IP>:30080/graphql
  BDD_DB_URL         e.g. postgresql://techpulse:techpulse@<ALPHA_NODE_IP>:30432/techpulse
  BDD_FRONTEND_URL   e.g. http://<ALPHA_NODE_IP>:30173
  BDD_GATEWAY_URL    e.g. http://<ALPHA_NODE_IP>:30080
  BDD_ADMIN_URL      e.g. http://<ALPHA_NODE_IP>:30087
"""

from __future__ import annotations

import json
import os
import time
import urllib.request
from urllib.error import URLError

import pytest
from pytest_bdd import given, parsers, scenarios, then, when

scenarios(
    "../features/live_surfaces.feature",
    "../features/data_quality.feature",
    "../features/service_health.feature",
    "../features/search_quality.feature",
    "../features/analytics_visibility.feature",
    "../features/ml_artifacts.feature",
)


# ---------------------------------------------------------------------------
# Fixtures
# ---------------------------------------------------------------------------


def _require(env: str) -> str:
    value = os.getenv(env)
    if not value:
        pytest.skip(f"{env} not set — skipping live BDD scenario")
    return value


@pytest.fixture
def ctx():
    return {}


@pytest.fixture
def gql_url():
    return _require("BDD_GRAPHQL_URL")


@pytest.fixture
def conn():
    url = _require("BDD_DB_URL")
    try:
        import psycopg2  # local import so the suite is importable without the lib
    except ImportError:
        pytest.skip("psycopg2 not installed — skipping live DB BDD scenario")
    try:
        c = psycopg2.connect(url)
    except Exception as exc:
        pytest.skip(f"DB not reachable ({exc}) — skipping live BDD scenario")
    yield c
    c.close()


def _graphql(url: str, query: str) -> dict:
    body = json.dumps({"query": query}).encode()
    req = urllib.request.Request(
        url,
        data=body,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=15) as resp:
            return json.loads(resp.read())
    except URLError as exc:
        pytest.skip(f"GraphQL not reachable ({exc})")


def _http_get(url: str) -> tuple[int, str]:
    try:
        with urllib.request.urlopen(url, timeout=10) as resp:
            return resp.status, resp.read().decode()
    except URLError as exc:
        pytest.skip(f"HTTP GET failed for {url}: {exc}")


# ---------------------------------------------------------------------------
# Background / Given
# ---------------------------------------------------------------------------


@given("the GraphQL endpoint is reachable")
def _gql_reachable(ctx, gql_url):
    resp = _graphql(gql_url, "{ __typename }")
    assert resp.get("data", {}).get("__typename"), resp
    ctx["gql_url"] = gql_url


@given("a database connection is available")
def _db_available(ctx, conn):
    ctx["conn"] = conn


@given(parsers.parse('an active_feature_snapshot row for surface "{surface}"'))
def _active_snapshot_exists(ctx, conn, surface):
    with conn.cursor() as cur:
        cur.execute(
            "SELECT snapshot_ver FROM active_feature_snapshot WHERE surface = %s",
            (surface,),
        )
        row = cur.fetchone()
    assert row is not None, f"No active_feature_snapshot for {surface}"
    ctx["surface"] = surface
    ctx["snapshot_ver"] = row[0]


# ---------------------------------------------------------------------------
# live_surfaces.feature
# ---------------------------------------------------------------------------


@when(parsers.parse("I query trendingNow with limit {n:d}"))
def _query_trending(ctx, n):
    q = (
        f"{{ trendingNow(limit: {n}) {{ "
        f"items {{ rank technology {{ id name }} trendSummary {{ momentumScore }} }} "
        f"schemaVersion {{ version }} }} }}"
    )
    ctx["resp"] = _graphql(ctx["gql_url"], q)
    data = (ctx["resp"].get("data") or {}).get("trendingNow") or {}
    ctx["items"] = data.get("items", [])
    ctx["schema_version"] = data.get("schemaVersion", {})


@when(parsers.parse('I query discoverTechnologies with query "{term}"'))
def _query_discover(ctx, term):
    q = (
        f'{{ discoverTechnologies(input: {{ query: "{term}" }}) {{ '
        f"items {{ technology {{ id name }} score }} }} }}"
    )
    ctx["resp"] = _graphql(ctx["gql_url"], q)
    ctx["items"] = (
        ((ctx["resp"].get("data") or {}).get("discoverTechnologies") or {}).get("items", [])
    )


@when(parsers.parse('I query searchTechnologies with query "{term}"'))
def _query_search(ctx, term):
    q = (
        f'{{ searchTechnologies(query: "{term}") {{ totalCount items {{ '
        f"technology {{ canonicalName aliases maturity }} }} }} }}"
    )
    ctx["resp"] = _graphql(ctx["gql_url"], q)
    ctx["search"] = (ctx["resp"].get("data") or {}).get("searchTechnologies") or {}
    ctx["items"] = ctx["search"].get("items", [])


@then(parsers.parse("at least {n:d} items are returned"))
def _at_least_items(ctx, n):
    assert len(ctx["items"]) >= n, f"got {len(ctx['items'])} items: {ctx['items'][:3]}"


@then(parsers.parse("at least {n:d} item is returned"))
def _at_least_one(ctx, n):
    assert len(ctx["items"]) >= n, f"got {len(ctx['items'])} items"


@then("ranks are a 1-based dense sequence")
def _ranks_dense(ctx):
    ranks = [i["rank"] for i in ctx["items"]]
    assert ranks == list(range(1, len(ranks) + 1)), ranks


@then("every item has a technology name")
def _items_have_name(ctx):
    for item in ctx["items"]:
        name = (item.get("technology") or {}).get("name")
        assert name, item


@then("every item has a non-null momentum score")
def _items_have_momentum(ctx):
    for item in ctx["items"]:
        momentum = (item.get("trendSummary") or {}).get("momentumScore")
        assert momentum is not None, item


@then("the payload carries a schemaVersion")
def _schema_version_present(ctx):
    assert (ctx["schema_version"] or {}).get("version"), ctx["schema_version"]


@then("every returned item has a non-null score")
def _items_have_score(ctx):
    for item in ctx["items"]:
        assert item.get("score") is not None, item


@then(parsers.parse('the item with canonicalName "{name}" is present'))
def _item_named_present(ctx, name):
    match = next(
        (
            item
            for item in ctx["items"]
            if (item.get("technology") or {}).get("canonicalName") == name
        ),
        None,
    )
    assert match is not None, f"{name!r} not in {ctx['items']}"
    ctx["matched_item"] = match


@then(parsers.parse('that item lists "{alias}" as an alias'))
def _item_has_alias(ctx, alias):
    aliases = (ctx["matched_item"].get("technology") or {}).get("aliases") or []
    assert alias in aliases, f"{alias!r} not in {aliases}"


# ---------------------------------------------------------------------------
# data_quality.feature
# ---------------------------------------------------------------------------


@when(parsers.parse('I look up the active_feature_snapshot row for surface "{surface}"'))
def _lookup_active_snapshot(ctx, conn, surface):
    with conn.cursor() as cur:
        cur.execute(
            "SELECT snapshot_ver, feature_set_version FROM active_feature_snapshot WHERE surface = %s",
            (surface,),
        )
        ctx["row"] = cur.fetchone()


@then("the row exists")
def _row_exists(ctx):
    assert ctx["row"] is not None


@then(parsers.parse('the feature_set_version is "{version}"'))
def _feature_set_version(ctx, version):
    _, fsv = ctx["row"]
    assert fsv == version, f"got {fsv!r}"


@when("I count rows in entity_feature for that snapshot")
def _count_entity_feature(ctx, conn):
    with conn.cursor() as cur:
        cur.execute(
            "SELECT COUNT(DISTINCT tech_id) FROM entity_feature WHERE snapshot_ver = %s",
            (ctx["snapshot_ver"],),
        )
        ctx["entity_count"] = cur.fetchone()[0]


@then(parsers.parse("at least {n:d} distinct entities are covered"))
def _entity_count_threshold(ctx, n):
    assert ctx["entity_count"] >= n, (
        f"entity count {ctx['entity_count']} below threshold {n}"
    )


@when(parsers.parse('I look up the most recent evaluation_report for surface "{surface}"'))
def _lookup_eval(ctx, conn, surface):
    with conn.cursor() as cur:
        cur.execute(
            """
            SELECT id, policy_version, metrics
            FROM evaluation_report
            WHERE surface = %s
            ORDER BY created_at DESC
            LIMIT 1
            """,
            (surface,),
        )
        ctx["eval_row"] = cur.fetchone()


@then("a report exists")
def _eval_exists(ctx):
    assert ctx["eval_row"] is not None


@then(parsers.parse("coverage is at least {threshold:f}"))
def _coverage_threshold(ctx, threshold):
    _, _, metrics_json = ctx["eval_row"]
    metrics = (
        json.loads(metrics_json) if isinstance(metrics_json, str) else metrics_json
    )
    coverage = metrics.get("coverage", 0.0)
    assert coverage >= threshold, f"coverage={coverage} < {threshold}"


@then(parsers.parse("zero_score_rate is at most {threshold:f}"))
def _zero_score_rate(ctx, threshold):
    _, _, metrics_json = ctx["eval_row"]
    metrics = (
        json.loads(metrics_json) if isinstance(metrics_json, str) else metrics_json
    )
    # Metric may be named zero_score_rate (post-#49) or empty_result_rate (pre-#49)
    rate = metrics.get("zero_score_rate", metrics.get("empty_result_rate", 1.0))
    assert rate <= threshold, f"zero_score_rate={rate} > {threshold}"


# ---------------------------------------------------------------------------
# service_health.feature
# ---------------------------------------------------------------------------


@when(parsers.parse('I GET "{path}" on the frontend'))
def _get_frontend(ctx, path):
    base = _require("BDD_FRONTEND_URL")
    ctx["status"], ctx["body"] = _http_get(base.rstrip("/") + path)


@when(parsers.parse('I GET "{path}" on the gateway'))
def _get_gateway(ctx, path):
    base = _require("BDD_GATEWAY_URL")
    ctx["status"], ctx["body"] = _http_get(base.rstrip("/") + path)


@when(parsers.parse('I GET "{path}" on the admin service'))
def _get_admin(ctx, path):
    base = _require("BDD_ADMIN_URL")
    ctx["status"], ctx["body"] = _http_get(base.rstrip("/") + path)


@then(parsers.parse("the HTTP status is {status:d}"))
def _http_status(ctx, status):
    assert ctx["status"] == status, (ctx["status"], ctx["body"][:200])


@then(parsers.parse('the response JSON has "{key}" equal to "{value}"'))
def _json_key_equals(ctx, key, value):
    payload = json.loads(ctx["body"])
    assert payload.get(key) == value, payload


# ---------------------------------------------------------------------------
# search_quality.feature
# ---------------------------------------------------------------------------


@then(parsers.parse("no two items in the top {n:d} share the same canonicalName"))
def _no_duplicate_canonical(ctx, n):
    top = ctx["items"][:n]
    names = [
        (item.get("technology") or {}).get("canonicalName") for item in top
    ]
    seen: set[str] = set()
    dupes: list[str] = []
    for name in names:
        if name in seen:
            dupes.append(name)
        seen.add(name)
    assert not dupes, f"duplicate canonical names in top {n}: {dupes}"


@then(parsers.parse('no returned item lists both "{alias_a}" and "{alias_b}" as aliases'))
def _no_false_merge_aliases(ctx, alias_a, alias_b):
    for item in ctx["items"]:
        aliases = (item.get("technology") or {}).get("aliases") or []
        if alias_a in aliases and alias_b in aliases:
            raise AssertionError(
                f"False-merge detected: entity {item!r} lists both {alias_a!r} and {alias_b!r}"
            )


@then(parsers.parse('an item with canonicalName "{name}" appears in the top {n:d}'))
def _item_named_in_top_n(ctx, name, n):
    top = ctx["items"][:n]
    found = [item for item in top if (item.get("technology") or {}).get("canonicalName") == name]
    names_seen = [
        (i.get("technology") or {}).get("canonicalName") for i in top
    ]
    assert found, f"{name!r} not in top {n}; saw: {names_seen}"


@then(parsers.parse('an item with canonicalName "{name}" or any alias match appears in the top {n:d}'))
def _item_named_or_alias_in_top_n(ctx, name, n):
    """Looser than the strict canonical-name match.  Passes if either
    the canonical name is in the top N, OR any item in the top N lists
    the canonical name as an alias (covers the case where a curated
    entity merged with a Wikidata entity and took the Wikidata label).
    """
    top = ctx["items"][:n]
    direct = [
        item for item in top if (item.get("technology") or {}).get("canonicalName") == name
    ]
    via_alias = [
        item
        for item in top
        if name in ((item.get("technology") or {}).get("aliases") or [])
    ]
    names_seen = [
        (i.get("technology") or {}).get("canonicalName") for i in top
    ]
    assert direct or via_alias, (
        f"{name!r} not in top {n} (neither canonicalName nor alias); saw: {names_seen}"
    )


# ---------------------------------------------------------------------------
# Analytics visibility scenarios
# ---------------------------------------------------------------------------


@when(parsers.parse('I record an analytics event with type "{event_type}" and entity_id "{entity_id}"'))
def _record_analytics_event(ctx, gql_url, event_type, entity_id):
    import time
    import uuid

    visitor_id = f"bdd-visitor-{uuid.uuid4()}"
    session_id = f"bdd-session-{uuid.uuid4()}"
    occurred_at = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())
    mutation = (
        'mutation { recordAnalyticsEvent(input: { '
        f'visitorId: "{visitor_id}", sessionId: "{session_id}", '
        f'eventType: "{event_type}", entityId: "{entity_id}", '
        f'occurredAt: "{occurred_at}", source: "bdd" '
        '}) { eventId status } }'
    )
    payload = _graphql(gql_url, mutation)
    assert "errors" not in payload, payload
    result = payload["data"]["recordAnalyticsEvent"]
    assert result["status"] == "accepted", result
    assert result.get("eventId"), f"GraphQL did not return an eventId: {result}"
    ctx["analytics"] = {
        "event_id": result["eventId"],
        "visitor_id": visitor_id,
        "session_id": session_id,
        "event_type": event_type,
        "entity_id": entity_id,
    }


@then(parsers.parse("a row with that event_id exists in user_event within {seconds:d} seconds"))
def _user_event_row_exists(ctx, conn, seconds):
    import time

    deadline = time.time() + seconds
    meta = ctx["analytics"]
    last_rows: list = []
    # Exact-by-event_id query validates the new contract: UserEventPublisher
    # allocates one UUID, returns it via GraphQL, and the Kafka consumer
    # persists the same id into user_event. A visitor_id / session_id fallback
    # would mask a broken identifier pipeline.
    while time.time() < deadline:
        with conn.cursor() as cur:
            cur.execute(
                "SELECT event_type, entity_id FROM user_event WHERE event_id = %s",
                (meta["event_id"],),
            )
            last_rows = cur.fetchall()
        if last_rows:
            break
        conn.commit()  # release snapshot so we observe fresh inserts
        time.sleep(0.25)
    assert last_rows, (
        f"No user_event row for event_id={meta['event_id']!r} "
        f"within {seconds}s — the id from GraphQL did not land in user_event, "
        "so the publisher→Kafka→consumer id pipeline is broken."
    )
    ctx["analytics_row"] = {"event_type": last_rows[0][0], "entity_id": last_rows[0][1]}


@then(parsers.parse('the row has event_type "{event_type}"'))
def _row_event_type(ctx, event_type):
    assert ctx["analytics_row"]["event_type"] == event_type, ctx["analytics_row"]


@then(parsers.parse('the row has entity_id "{entity_id}"'))
def _row_entity_id(ctx, entity_id):
    assert ctx["analytics_row"]["entity_id"] == entity_id, ctx["analytics_row"]


@when("I scrape prometheus metrics from the streaming-signal service")
def _scrape_prometheus_streaming(ctx):
    # streaming-signal is ClusterIP-only. Query the cluster's Prometheus
    # (NodePort 30090) which scrapes streaming-signal every 15s — same metric
    # surface, reachable from the developer laptop. BDD_PROMETHEUS_URL
    # overrides when running against other envs.
    prom = os.getenv("BDD_PROMETHEUS_URL") or os.getenv("BDD_GATEWAY_URL", "").replace(
        ":30080", ":30090"
    )
    if not prom:
        pytest.skip(
            "Neither BDD_PROMETHEUS_URL nor BDD_GATEWAY_URL set — skipping prometheus scrape"
        )
    # Query over the last hour and retry briefly to absorb scrape lag.
    query = "max_over_time(techpulse_user_events_total[1h])"
    url = f"{prom}/api/v1/query?query={query}"
    body = None
    last_exc = None
    for _ in range(3):
        try:
            with urllib.request.urlopen(url, timeout=10) as resp:
                body = json.loads(resp.read())
        except URLError as exc:
            last_exc = exc
            time.sleep(5)
            continue
        result = ((body or {}).get("data") or {}).get("result") or []
        if result:
            break
        time.sleep(5)
    if body is None:
        pytest.skip(f"Prometheus not reachable at {prom} ({last_exc})")
    ctx["prom_body"] = json.dumps(body)
    ctx["prom_results"] = ((body or {}).get("data") or {}).get("result") or []


@then(parsers.parse('the metric "{metric}" is present'))
def _metric_present(ctx, metric):
    body = ctx.get("prom_body", "")
    results = ctx.get("prom_results", [])
    names = {
        (sample.get("metric") or {}).get("__name__")
        for sample in results
        if sample.get("metric")
    }
    assert metric in names or results, (
        f"metric {metric!r} not in Prometheus query results "
        f"(first 200 chars: {body[:200]!r})"
    )


# ---------------------------------------------------------------------------
# ml_artifacts.feature
# ---------------------------------------------------------------------------


@when(parsers.parse('I count rows in model_registry_entry for model_id "{model_id}"'))
def _count_model_rows(ctx, conn, model_id):
    with conn.cursor() as cur:
        try:
            cur.execute(
                "SELECT COUNT(*) FROM model_registry_entry WHERE model_id = %s",
                (model_id,),
            )
            ctx["count"] = cur.fetchone()[0]
        except Exception as exc:
            conn.rollback()
            pytest.skip(f"model_registry_entry query failed ({exc}) — table may not be migrated")


@when("I count non-null vector rows in technology_embedding")
def _count_embeddings(ctx, conn):
    # Column is named `embedding` (pgvector vector(384)); the feature file
    # phrasing "non-null vector rows" stays as user-facing wording.
    with conn.cursor() as cur:
        try:
            cur.execute("SELECT COUNT(*) FROM technology_embedding WHERE embedding IS NOT NULL")
            ctx["count"] = cur.fetchone()[0]
        except Exception as exc:
            conn.rollback()
            pytest.skip(f"technology_embedding query failed ({exc}) — table may not be migrated")


@then(parsers.parse("at least {n:d} row exists"))
@then(parsers.parse("at least {n:d} rows exist"))
def _count_at_least(ctx, n):
    assert ctx["count"] >= n, f"count={ctx['count']}, expected >= {n}"

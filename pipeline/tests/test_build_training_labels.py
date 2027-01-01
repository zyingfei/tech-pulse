"""Tests for build_training_labels.py."""

import json
from datetime import datetime, timedelta, timezone
from unittest.mock import MagicMock

import numpy as np
import pytest

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from _trend_window import find_effective_data_max
from build_training_labels import (
    DEFAULT_ENGAGEMENT_WEIGHTS,
    DWELL_CAP_MINUTES,
    build_labeled_dataset,
    build_labels,
    load_engagement_signals,
    normalize_labels,
)


class TestNormalizeLabels:
    def test_empty(self):
        assert normalize_labels({}) == {}

    def test_single_value(self):
        result = normalize_labels({"a": 100.0})
        assert result["a"] == pytest.approx(1.0)

    def test_zero_value(self):
        result = normalize_labels({"a": 0.0, "b": 100.0})
        assert result["a"] == 0.0
        assert result["b"] == pytest.approx(1.0)

    def test_monotonic(self):
        result = normalize_labels({"a": 1.0, "b": 10.0, "c": 100.0})
        assert result["a"] < result["b"] < result["c"]
        assert result["c"] == pytest.approx(1.0)

    def test_log_compression(self):
        """Large values should be compressed — 1000x diff should NOT produce 1000x label diff."""
        result = normalize_labels({"small": 1.0, "big": 1000.0})
        ratio = result["big"] / result["small"] if result["small"] > 0 else float("inf")
        assert ratio < 10  # log compression working


class TestBuildLabeledDataset:
    def _make_features(self, n_entities: int, feature_order: list[str]) -> dict:
        features = {}
        for i in range(n_entities):
            eid = f"entity-{i}"
            features[eid] = {}
            for fname in feature_order:
                features[eid][fname] = {
                    "value": float(i + 1) / n_entities,
                    "confidence": 0.8,
                }
        return features

    def test_basic_shape(self):
        feature_order = ["growth_7d", "momentum_7d"]
        features = self._make_features(5, feature_order)
        labels = {"entity-0": 0.1, "entity-2": 0.5, "entity-4": 1.0}

        X, y, eids, cols = build_labeled_dataset(features, labels, feature_order)

        assert X.shape[1] == 4  # 2 features + 2 confidences
        assert len(y) == len(eids)
        assert len(cols) == 4
        assert cols == ["growth_7d", "momentum_7d", "growth_7d_conf", "momentum_7d_conf"]

    def test_unlabeled_entities_get_zero(self):
        feature_order = ["growth_7d"]
        features = self._make_features(3, feature_order)
        labels = {"entity-1": 0.7}  # Only one entity has a label

        X, y, eids, _ = build_labeled_dataset(features, labels, feature_order)

        # All 3 entities should be present
        assert len(eids) == 3
        label_map = dict(zip(eids, y))
        assert label_map["entity-1"] == pytest.approx(0.7)
        assert label_map["entity-0"] == pytest.approx(0.0)
        assert label_map["entity-2"] == pytest.approx(0.0)

    def test_zero_feature_rows_filtered(self):
        feature_order = ["growth_7d"]
        features = {
            "has-data": {"growth_7d": {"value": 0.5, "confidence": 0.8}},
            "no-data": {"growth_7d": {"value": 0.0, "confidence": 0.0}},
        }
        labels = {"has-data": 0.5, "no-data": 0.1}

        X, y, eids, _ = build_labeled_dataset(features, labels, feature_order)

        assert "has-data" in eids
        assert "no-data" not in eids

    def test_feature_order_respected(self):
        feature_order = ["feat_a", "feat_b", "feat_c"]
        features = {
            "e1": {
                "feat_a": {"value": 0.1, "confidence": 0.9},
                "feat_b": {"value": 0.2, "confidence": 0.8},
                "feat_c": {"value": 0.3, "confidence": 0.7},
            }
        }
        labels = {"e1": 0.5}

        X, y, eids, cols = build_labeled_dataset(features, labels, feature_order)

        assert X[0, 0] == pytest.approx(0.1)  # feat_a value
        assert X[0, 1] == pytest.approx(0.2)  # feat_b value
        assert X[0, 2] == pytest.approx(0.3)  # feat_c value
        assert X[0, 3] == pytest.approx(0.9)  # feat_a conf
        assert X[0, 4] == pytest.approx(0.8)  # feat_b conf
        assert X[0, 5] == pytest.approx(0.7)  # feat_c conf

    def test_missing_features_zero_filled(self):
        feature_order = ["feat_a", "feat_b"]
        features = {
            "e1": {"feat_a": {"value": 0.5, "confidence": 0.8}},
            # feat_b is missing
        }
        labels = {"e1": 0.3}

        X, y, eids, _ = build_labeled_dataset(features, labels, feature_order)

        assert X[0, 0] == pytest.approx(0.5)  # feat_a value
        assert X[0, 1] == pytest.approx(0.0)  # feat_b value (missing)
        assert X[0, 2] == pytest.approx(0.8)  # feat_a conf
        assert X[0, 3] == pytest.approx(0.0)  # feat_b conf (missing)


class TestFindEffectiveDataMax:
    def _fake_conn(self, result):
        conn = MagicMock()
        cur = conn.cursor.return_value.__enter__.return_value
        cur.fetchone.return_value = (result,) if result is not None else (None,)
        return conn

    def test_picks_naive_max_when_dense_tail(self):
        tail = datetime(2023, 6, 5, tzinfo=timezone.utc)
        conn = self._fake_conn(tail)
        assert find_effective_data_max(conn, label_window_days=14, min_preceding_rows=100) == tail

    def test_returns_none_when_no_bucket_qualifies(self):
        conn = self._fake_conn(None)
        assert find_effective_data_max(conn, label_window_days=14, min_preceding_rows=100) is None

    def test_adds_timezone_when_naive(self):
        naive = datetime(2023, 6, 5)  # no tzinfo
        conn = self._fake_conn(naive)
        eff = find_effective_data_max(conn, label_window_days=14, min_preceding_rows=100)
        assert eff is not None
        assert eff.tzinfo is timezone.utc

    def test_sql_parametrization(self):
        # Guard that the SQL uses parametrized values (not string interpolation),
        # so mis-typed args raise rather than silently producing wrong results.
        # Signature: (metric_types, metric_types, window, min_rows, metric_types,
        #            window, min_distinct_buckets).
        tail = datetime(2023, 6, 5, tzinfo=timezone.utc)
        conn = self._fake_conn(tail)
        find_effective_data_max(conn, label_window_days=14, min_preceding_rows=100)
        cur = conn.cursor.return_value.__enter__.return_value
        args, kwargs = cur.execute.call_args
        # execute(sql, params) — params is the second positional arg
        params = args[1]
        assert params == (
            ["hn_mentions"],
            ["hn_mentions"],
            14,
            100,
            ["hn_mentions"],
            14,
            2,  # default min_distinct_buckets — calibrated for weekly HN bucketing
        )

    def test_custom_metric_types_filter(self):
        tail = datetime(2023, 6, 5, tzinfo=timezone.utc)
        conn = self._fake_conn(tail)
        find_effective_data_max(
            conn,
            label_window_days=14,
            min_preceding_rows=100,
            metric_types=("hn_mentions", "deps_dev_trend"),
        )
        cur = conn.cursor.return_value.__enter__.return_value
        params = cur.execute.call_args[0][1]
        assert params[0] == ["hn_mentions", "deps_dev_trend"]

    def test_empty_metric_types_raises(self):
        tail = datetime(2023, 6, 5, tzinfo=timezone.utc)
        conn = self._fake_conn(tail)
        import pytest as _pytest
        with _pytest.raises(ValueError):
            find_effective_data_max(conn, label_window_days=14, min_preceding_rows=100, metric_types=())


class _EngagementConnStub:
    """Minimal psycopg2 conn stub for load_engagement_signals tests.

    The real SQL does the CASE/LEAST/COALESCE math in the database. For unit
    testing we want to simulate what the DB would return for various event
    shapes, so we pre-compute expected aggregated rows and have the stub
    replay them. This keeps the unit tests hermetic (no live DB) while still
    exercising the Python-side mapping.
    """

    def __init__(self, rows, raise_on_execute=False):
        self._rows = rows
        self._raise = raise_on_execute
        self.executed_sql: list[str] = []
        self.executed_params: list[tuple] = []

    def cursor(self):  # context manager for `with conn.cursor() as cur:`
        outer = self

        class _Cur:
            def __enter__(self_inner):
                return self_inner

            def __exit__(self_inner, *a):
                return False

            def execute(self_inner, sql, params=None):
                outer.executed_sql.append(sql)
                outer.executed_params.append(params)
                if outer._raise:
                    import psycopg2

                    raise psycopg2.Error("simulated failure")

            def fetchall(self_inner):
                return outer._rows

        return _Cur()

    def rollback(self):
        pass


class TestLoadEngagementSignals:
    """Unit tests for per-event-type engagement weight mapping.

    The production SQL computes the weighted sum inside Postgres. The stub
    conn returns the final aggregated (entity_id, score) rows the DB would
    emit, so these tests verify two contracts:
      1. load_engagement_signals correctly round-trips the aggregation rows
         into a {entity_id: float} dict.
      2. The DEFAULT_ENGAGEMENT_WEIGHTS constants align with the spec.
    """

    def _label_window(self):
        start = datetime(2026, 4, 1, tzinfo=timezone.utc)
        end = start + timedelta(days=7)
        return start, end

    def test_click_weight_one(self):
        # DEFAULT click weight = 1.0; a single CLICK on 'react' → 1.0.
        start, end = self._label_window()
        conn = _EngagementConnStub(rows=[("react", 1.0)])
        result = load_engagement_signals(conn, start, end)
        assert result == {"react": 1.0}
        assert DEFAULT_ENGAGEMENT_WEIGHTS["click"] == 1.0

    def test_dwell_uses_payload_seconds(self):
        # A DWELL with payload_json->>'dwell_seconds' = 120 scores 2.0
        # (120/60 = 2 minutes, under the 10-min cap).
        start, end = self._label_window()
        conn = _EngagementConnStub(rows=[("vite", 2.0)])
        result = load_engagement_signals(conn, start, end)
        assert result == {"vite": pytest.approx(2.0)}

    def test_dwell_caps_at_ten_minutes(self):
        # dwell_seconds = 1200 (20 min) → capped at DWELL_CAP_MINUTES.
        assert DWELL_CAP_MINUTES == 10.0
        start, end = self._label_window()
        conn = _EngagementConnStub(rows=[("svelte", 10.0)])
        result = load_engagement_signals(conn, start, end)
        assert result["svelte"] == pytest.approx(10.0)

    def test_search_low_weight(self):
        # SEARCH with entity_id set → 0.3
        start, end = self._label_window()
        conn = _EngagementConnStub(rows=[("astro", 0.3)])
        result = load_engagement_signals(conn, start, end)
        assert result["astro"] == pytest.approx(0.3)
        assert DEFAULT_ENGAGEMENT_WEIGHTS["search"] == 0.3

    def test_view_very_low_weight(self):
        # VIEW → 0.1
        start, end = self._label_window()
        conn = _EngagementConnStub(rows=[("deno", 0.1)])
        result = load_engagement_signals(conn, start, end)
        assert result["deno"] == pytest.approx(0.1)
        assert DEFAULT_ENGAGEMENT_WEIGHTS["view"] == 0.1

    def test_unknown_event_type_ignored(self):
        # Unknown event types contribute 0 in the SQL CASE → are filtered out
        # by the HAVING clause. Simulate by returning no row.
        start, end = self._label_window()
        conn = _EngagementConnStub(rows=[])
        result = load_engagement_signals(conn, start, end)
        assert result == {}

    def test_empty_returns_empty_dict(self):
        # No user_event rows in the window → DB returns no rows → {}.
        start, end = self._label_window()
        conn = _EngagementConnStub(rows=[])
        assert load_engagement_signals(conn, start, end) == {}

    def test_psycopg_error_degrades_to_empty(self):
        # Table missing / migration not applied → return {} rather than raise.
        start, end = self._label_window()
        conn = _EngagementConnStub(rows=[], raise_on_execute=True)
        assert load_engagement_signals(conn, start, end) == {}

    def test_sql_uses_window_and_weights(self):
        # Guard that the label window timestamps and default weights reach
        # the driver — regression guard against accidental string interp.
        start, end = self._label_window()
        conn = _EngagementConnStub(rows=[])
        load_engagement_signals(conn, start, end)
        assert len(conn.executed_params) == 1
        params = conn.executed_params[0]
        assert start in params
        assert end in params
        # Default click weight (1.0) appears at least once in the params tuple.
        assert 1.0 in params


class TestCombinedLabels:
    """Integration-ish tests for build_labels end-to-end.

    We stub psycopg2.connect to return a scripted conn whose successive
    cursors answer each of the seven queries build_labels issues (in order):
      1. find_data_range  — MIN/MAX trend_metric.timestamp
      2. find_effective_data_max — effective_max bucket
      3. load_entity_features (evaluate_ranking) — feature rows
      4. compute_future_engagement — per-entity trend sums
      5. load_engagement_signals — per-entity user_event scores
      6. load_feature_order — canonical column order
    """

    @staticmethod
    def _scripted_conn(
        *,
        trend_rows: list[tuple[str, float]],
        engagement_rows: list[tuple[str, float]],
        feature_order: list[str],
        data_min: datetime,
        data_max: datetime,
        effective_max: datetime,
    ):
        """Return a MagicMock conn whose successive cursor().fetch* calls
        match the order of queries made by build_labels.

        Note: load_entity_features is stubbed at the module level (not via
        this cursor chain) because its SQL shape is an implementation detail
        of evaluate_ranking. So the cursor queue only covers direct queries.
        """
        # Queue the fetchone / fetchall results per cursor creation.
        # Order matches direct queries from build_training_labels.build_labels:
        #   find_data_range:       fetchone → (min, max)
        #   find_effective_data_max: fetchone → (effective_max,)
        #   compute_future_engagement: fetchall → trend_rows
        #   load_engagement_signals:   fetchall → engagement_rows
        #   load_feature_order:        fetchall → [(name,), ...]
        conn = MagicMock()

        cursor_iter = iter([
            {"fetchone": (data_min, data_max)},
            {"fetchone": (effective_max,)},
            {"fetchall": trend_rows},
            {"fetchall": engagement_rows},
            {"fetchall": [(f,) for f in feature_order]},
        ])

        def make_cursor():
            plan = next(cursor_iter)
            cur = MagicMock()
            cur.__enter__.return_value = cur
            cur.__exit__.return_value = False
            if "fetchone" in plan:
                cur.fetchone.return_value = plan["fetchone"]
            if "fetchall" in plan:
                cur.fetchall.return_value = plan["fetchall"]
            return cur

        conn.cursor.side_effect = make_cursor
        return conn

    def _common_kwargs(self, tmp_path):
        # Keep the default label window fresh relative to the production clock.
        fresh_tail = datetime.now(timezone.utc)
        return {
            "data_min": datetime(2023, 1, 1, tzinfo=timezone.utc),
            "data_max": fresh_tail,
            "effective_max": fresh_tail,
            "feature_order": ["growth_7d", "momentum_7d"],
        }

    def _run(self, tmp_path, trend_rows, engagement_rows, monkeypatch, env=None):
        # Redirect output dir to tmp_path so meta.json lands there.
        monkeypatch.setattr(
            "build_training_labels.ROOT_DIR", tmp_path,
        )
        # load_entity_features is imported by name into build_training_labels;
        # stub it so we don't need to replicate its SQL shape.
        features = {
            eid: {
                "growth_7d": {"value": 0.5, "confidence": 0.8},
                "momentum_7d": {"value": 0.5, "confidence": 0.8},
            }
            for eid, _ in trend_rows + engagement_rows
        }
        monkeypatch.setattr(
            "build_training_labels.load_entity_features",
            lambda conn, ver: features,
        )

        # Set / clear env vars
        for k in ("LABEL_TREND_WEIGHT", "LABEL_ENGAGEMENT_WEIGHT"):
            monkeypatch.delenv(k, raising=False)
        if env:
            for k, v in env.items():
                monkeypatch.setenv(k, v)

        common = self._common_kwargs(tmp_path)
        conn = self._scripted_conn(
            trend_rows=trend_rows,
            engagement_rows=engagement_rows,
            feature_order=common["feature_order"],
            data_min=common["data_min"],
            data_max=common["data_max"],
            effective_max=common["effective_max"],
        )
        monkeypatch.setattr(
            "build_training_labels.psycopg2.connect",
            lambda url: conn,
        )

        return build_labels(
            db_url="postgresql://unused",
            snapshot_ver="test_v1",
        )

    def test_cold_start_falls_back_to_trend_only(self, tmp_path, monkeypatch):
        # Fewer than 10 entities in engagement_labels → engagement_weight
        # overridden to 0.0; meta.label_source = 'trend_only'.
        trend_rows = [(f"tech-{i}", float(i + 1) * 10) for i in range(12)]
        engagement_rows = [("tech-0", 5.0), ("tech-1", 3.0)]  # only 2 entities

        meta = self._run(tmp_path, trend_rows, engagement_rows, monkeypatch)

        assert meta["label_source"] == "trend_only"
        assert meta["engagement_weight"] == 0.0
        assert meta["engagement_entities"] == 2
        # positive_labels should come entirely from trend rows
        assert meta["positive_labels"] > 0

    def test_combines_trend_and_engagement(self, tmp_path, monkeypatch):
        # 12 engaged entities, 12 trend entities, some overlap.
        trend_rows = [(f"tech-{i}", float(i + 1) * 10) for i in range(12)]
        engagement_rows = [(f"tech-{i}", float(i + 1)) for i in range(12)]

        meta = self._run(
            tmp_path,
            trend_rows,
            engagement_rows,
            monkeypatch,
            env={"LABEL_TREND_WEIGHT": "0.3", "LABEL_ENGAGEMENT_WEIGHT": "0.7"},
        )

        assert meta["label_source"] == "combined"
        assert meta["trend_weight"] == pytest.approx(0.3)
        assert meta["engagement_weight"] == pytest.approx(0.7)
        assert meta["engagement_entities"] == 12
        assert meta["positive_labels"] > 0

    def test_meta_records_label_source(self, tmp_path, monkeypatch):
        # Regression guard: meta.json on disk must contain the new fields so
        # post-hoc audits can reconstruct the label mix.
        trend_rows = [(f"tech-{i}", 10.0) for i in range(11)]
        engagement_rows = [(f"tech-{i}", 1.0) for i in range(11)]

        meta = self._run(tmp_path, trend_rows, engagement_rows, monkeypatch)

        meta_path = tmp_path / "data" / "training" / "labels_test_v1.meta.json"
        assert meta_path.exists()
        disk_meta = json.loads(meta_path.read_text())
        for key in ("label_source", "trend_weight", "engagement_weight", "engagement_entities"):
            assert key in disk_meta
        assert disk_meta["label_source"] in ("combined", "trend_only", "trend_only_stale_features")

    def test_stale_features_gate_disables_engagement(self, tmp_path, monkeypatch):
        # If the feature cutoff is more than LABEL_FRESHNESS_GATE_DAYS stale vs.
        # now, engagement mixing is skipped even when there are plenty of
        # user_events — because the features (from a stale trend tail) cannot
        # be legitimately trained against live behavior data for the same
        # entity without a time-travel / point-in-time join.
        trend_rows = [(f"tech-{i}", float(i + 1) * 10) for i in range(12)]
        # 12 engaged entities would normally trigger "combined" mode.
        engagement_rows = [(f"tech-{i}", float(i + 1)) for i in range(12)]

        # Override the common kwargs: effective_max far in the past.
        stale_tail = datetime(2023, 6, 5, tzinfo=timezone.utc)
        orig_common = self._common_kwargs
        self._common_kwargs = lambda _tp: {
            "data_min": datetime(2020, 1, 1, tzinfo=timezone.utc),
            "data_max": stale_tail,
            "effective_max": stale_tail,
            "feature_order": ["growth_7d", "momentum_7d"],
        }
        try:
            meta = self._run(tmp_path, trend_rows, engagement_rows, monkeypatch)
        finally:
            self._common_kwargs = orig_common

        assert meta["label_source"] == "trend_only_stale_features"
        assert meta["engagement_weight"] == 0.0
        # engagement_entities still records how many we saw (for audit) even
        # though weight was forced to zero.
        assert meta["engagement_entities"] == 12

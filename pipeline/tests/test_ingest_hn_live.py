"""Unit tests for ingest_hn_live.py — Algolia + Firebase live HN adapters.

All HTTP is mocked.  We exercise:
  - Algolia pagination + cache hit on second call
  - Algolia 429 → backoff + success
  - Algolia 4xx persistent → auto-fallback to Firebase
  - Empty window → exits cleanly, coverage records 0 rows
  - Output schema matches canonical HN partition schema (id, title, score,
    timestamp, comment_count, date)
"""

from __future__ import annotations

import json
import sys
import tempfile
from datetime import datetime, timedelta, timezone
from pathlib import Path
from unittest.mock import MagicMock

import polars as pl
import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

import ingest_hn_live as hl  # noqa: E402


# --------------------------------------------------------------------------- #
# Helpers                                                                     #
# --------------------------------------------------------------------------- #


def _mk_algolia_hit(i: int, ts: int) -> dict:
    return {
        "objectID": str(10_000 + i),
        "title": f"live story {i}",
        "points": 100 + i,
        "num_comments": i,
        "created_at_i": ts,
    }


def _mk_algolia_page(hits: list[dict]) -> dict:
    return {"hits": hits, "nbHits": len(hits), "page": 0}


class _Resp:
    """Minimal response stand-in for requests.Session.get().

    Avoid pulling in ``responses`` or ``requests-mock`` as test dependencies
    — we only need ``status_code`` and ``json()``.
    """

    def __init__(self, status: int, payload: object, raise_on_json: bool = False):
        self.status_code = status
        self._payload = payload
        self._raise_on_json = raise_on_json
        self.text = "" if payload is None else json.dumps(payload)

    def json(self):
        if self._raise_on_json:
            raise ValueError("not json")
        return self._payload


def _session_with_responses(responses: list[_Resp]) -> MagicMock:
    """Build a MagicMock session whose .get() yields ``responses`` in order.

    If more calls are made than responses provided, the last response is
    repeated — matches the real-world case of a persistent error that keeps
    producing the same status.
    """
    sess = MagicMock()
    it = iter(responses)
    last = [None]

    def _get(url, **kwargs):
        try:
            r = next(it)
            last[0] = r
        except StopIteration:
            r = last[0]
        return r

    sess.get.side_effect = _get
    return sess


@pytest.fixture(autouse=True)
def _cache_root_tmp(tmp_path, monkeypatch):
    """Every test gets an isolated cache root so cache-hit behaviour is
    deterministic across test invocations."""
    monkeypatch.setenv("TECHPULSE_CACHE_ROOT", str(tmp_path / "cache"))


@pytest.fixture(autouse=True)
def _no_real_sleep(monkeypatch):
    """Collapse throttle + retry sleeps so the suite runs instantly."""
    monkeypatch.setattr(hl.time, "sleep", lambda _s: None)


# --------------------------------------------------------------------------- #
# Algolia path                                                                #
# --------------------------------------------------------------------------- #


class TestAlgoliaHappyPath:
    """Call-count assertions: collapse hourly sharding to a single shard
    so the call math stays simple. The real sharding behavior (720
    shards over 30 days) is exercised in TestAlgoliaSharding below."""

    @pytest.fixture(autouse=True)
    def _collapse_sharding(self, monkeypatch):
        # Huge shard size — always collapses to exactly 1 shard regardless
        # of window_days / clock time alignment.
        monkeypatch.setattr(hl, "ALGOLIA_SHARD_SIZE_SECONDS", 365 * 86400)

    def test_pagination_stops_when_page_under_cap(self, tmp_path):
        """hitsPerPage=1000 returns page 0 with 2 hits → we stop (2 < 1000)."""
        now = datetime(2026, 4, 20, tzinfo=timezone.utc)
        hits = [_mk_algolia_hit(i, int(now.timestamp()) - 86400 * i) for i in range(2)]
        sess = _session_with_responses(
            [_Resp(200, _mk_algolia_page(hits))]
        )

        rc = hl.run(
            source="algolia",
            window_days=30,
            output_path=str(tmp_path / "out.parquet"),
            now=now,
            session=sess,
        )
        assert rc == 0
        parts = list((tmp_path / "out.parquet").glob("part-*.parquet"))
        assert len(parts) == 1
        df = pl.read_parquet(parts[0])
        assert set(df.columns) == {
            "id", "title", "score", "timestamp", "comment_count", "date"
        }
        assert df.schema["date"] == pl.Date
        assert len(df) == 2
        # sess.get should have been called exactly once (page 0 only).
        assert sess.get.call_count == 1

    def test_cache_hit_on_second_run(self, tmp_path):
        """Second run with the same window + page reads from cache —
        sess.get must NOT be called the second time."""
        now = datetime(2026, 4, 20, tzinfo=timezone.utc)
        hits = [_mk_algolia_hit(0, int(now.timestamp()) - 3600)]

        sess1 = _session_with_responses([_Resp(200, _mk_algolia_page(hits))])
        out = tmp_path / "out.parquet"
        rc1 = hl.run(
            source="algolia",
            window_days=30,
            output_path=str(out),
            now=now,
            session=sess1,
        )
        assert rc1 == 0
        assert sess1.get.call_count == 1

        # Second run with same window — the cache file lives under
        # TECHPULSE_CACHE_ROOT/downloads/hn_algolia/, which was set per-test
        # via the fixture.  Pass a session whose .get() would fail so we
        # assert cache was actually hit (no network I/O).
        sess2 = MagicMock()
        sess2.get.side_effect = AssertionError("should not be called on cache hit")

        rc2 = hl.run(
            source="algolia",
            window_days=30,
            output_path=str(out),
            now=now,
            session=sess2,
        )
        assert rc2 == 0
        assert sess2.get.call_count == 0

    def test_429_backoff_then_success(self, tmp_path):
        """HTTP 429 once → retry with backoff → 200 → rows returned."""
        now = datetime(2026, 4, 20, tzinfo=timezone.utc)
        hits = [_mk_algolia_hit(0, int(now.timestamp()) - 3600)]
        sess = _session_with_responses(
            [
                _Resp(429, {"err": "rate limited"}),
                _Resp(200, _mk_algolia_page(hits)),
            ]
        )

        rc = hl.run(
            source="algolia",
            window_days=30,
            output_path=str(tmp_path / "out.parquet"),
            now=now,
            session=sess,
        )
        assert rc == 0
        # First request = 429, second = 200.
        assert sess.get.call_count == 2

    def test_5xx_backoff_then_success(self, tmp_path):
        """HTTP 503 once → retry with backoff → 200."""
        now = datetime(2026, 4, 20, tzinfo=timezone.utc)
        hits = [_mk_algolia_hit(0, int(now.timestamp()) - 3600)]
        sess = _session_with_responses(
            [
                _Resp(503, None),
                _Resp(200, _mk_algolia_page(hits)),
            ]
        )
        rc = hl.run(
            source="algolia",
            window_days=30,
            output_path=str(tmp_path / "out.parquet"),
            now=now,
            session=sess,
        )
        assert rc == 0

    def test_empty_window_writes_zero_row_coverage(self, tmp_path, monkeypatch):
        """Empty hits → 0 rows in partition, coverage records 0."""
        now = datetime(2026, 4, 20, tzinfo=timezone.utc)
        sess = _session_with_responses([_Resp(200, _mk_algolia_page([]))])

        # Point coverage writes at a tmp dir so assertions are local.
        cov_dir = tmp_path / "coverage"
        monkeypatch.setattr(hl, "write_coverage", _fake_write_coverage(cov_dir))

        rc = hl.run(
            source="algolia",
            window_days=30,
            output_path=str(tmp_path / "out.parquet"),
            now=now,
            session=sess,
        )
        assert rc == 0
        coverage = json.loads((cov_dir / "hn_live.json").read_text())
        assert coverage["source"] == "hn_live"
        assert coverage["rows_ingested"] == 0


# --------------------------------------------------------------------------- #
# Algolia sharding — works around the 1000-hit server-side cap                #
# --------------------------------------------------------------------------- #


class TestAlgoliaSharding:
    """Algolia caps each query at 1000 total hits regardless of pagination.
    The ingest shards the requested window into clock-hour buckets so each
    query stays under the cap AND so overlapping windows across days
    produce identical cache keys (download-once-per-day contract)."""

    def test_one_day_window_produces_24_to_25_shards(self, tmp_path):
        """A 1-day window produces 24 hourly shards (clock-hour aligned)
        — may produce 25 when the window boundary doesn't land on a clock
        hour, because the final shard extends past the raw `to_epoch`."""
        # Align `now` to a clock hour so we get exactly 24 shards.
        now = datetime(2026, 4, 20, 12, 0, 0, tzinfo=timezone.utc)
        hits = [_mk_algolia_hit(0, int(now.timestamp()) - 1800)]
        sess = _session_with_responses([_Resp(200, _mk_algolia_page(hits))] * 30)
        rc = hl.run(
            source="algolia",
            window_days=1,
            output_path=str(tmp_path / "out.parquet"),
            now=now,
            session=sess,
        )
        assert rc == 0
        # 24 hourly shards → 24 HTTP calls (none cached yet).
        assert sess.get.call_count == 24

    def test_hour_aligned_windows_are_cache_stable(self, tmp_path):
        """A run at T and another at T+5min share overlapping hour shards.
        The second run's overlapping hours must be cache hits."""
        now1 = datetime(2026, 4, 20, 12, 7, 0, tzinfo=timezone.utc)
        now2 = datetime(2026, 4, 20, 12, 13, 0, tzinfo=timezone.utc)
        # 1-day window → 24 hourly shards for each run; 23 overlap.

        sess1 = _session_with_responses(
            [_Resp(200, _mk_algolia_page([_mk_algolia_hit(0, int(now1.timestamp()) - 1800)]))]
            * 30  # enough stubs for all shards
        )
        rc1 = hl.run(
            source="algolia", window_days=1,
            output_path=str(tmp_path / "out.parquet"),
            now=now1, session=sess1,
        )
        assert rc1 == 0
        first_call_count = sess1.get.call_count

        # Second run — most shards should hit cache.
        sess2 = _session_with_responses(
            [_Resp(200, _mk_algolia_page([_mk_algolia_hit(0, int(now2.timestamp()) - 1800)]))]
            * 30
        )
        rc2 = hl.run(
            source="algolia", window_days=1,
            output_path=str(tmp_path / "out.parquet"),
            now=now2, session=sess2,
        )
        assert rc2 == 0
        # At most 1 new hour was crossed (the now2 hour — but both run
        # at 12:xx so alignment keeps the hours identical). Expect the
        # second run to make STRICTLY FEWER calls than the first thanks
        # to caching.
        assert sess2.get.call_count < first_call_count


# --------------------------------------------------------------------------- #
# Fallback: Algolia 4xx → Firebase                                            #
# --------------------------------------------------------------------------- #


class TestAlgoliaFallback:
    def test_3x_4xx_triggers_firebase_fallback(self, tmp_path):
        """3 consecutive 4xx on Algolia → switch to Firebase for the rest."""
        now = datetime(2026, 4, 20, tzinfo=timezone.utc)
        # Build: (Algolia) 3 × 403, then (Firebase) maxitem + one story item
        # with a timestamp inside the window + one item outside the window.
        from_epoch = int((now - timedelta(days=30)).timestamp())

        fb_item_in_window = {
            "id": 42,
            "type": "story",
            "title": "fallback story",
            "score": 50,
            "descendants": 3,
            "time": from_epoch + 1000,
        }
        fb_item_out_of_window = {
            "id": 41,
            "type": "story",
            "title": "too old",
            "score": 9,
            "descendants": 0,
            "time": from_epoch - 1,  # triggers early stop
        }
        sess = _session_with_responses(
            [
                _Resp(403, {"err": "blocked"}),
                _Resp(403, {"err": "blocked"}),
                _Resp(403, {"err": "blocked"}),
                _Resp(200, 42),  # maxitem.json
                _Resp(200, fb_item_in_window),
                _Resp(200, fb_item_out_of_window),
            ]
        )

        rc = hl.run(
            source="algolia",
            window_days=30,
            output_path=str(tmp_path / "out.parquet"),
            now=now,
            session=sess,
            max_items=50,
        )
        assert rc == 0

        # Metadata file records the fallback.
        meta = json.loads(
            (tmp_path / "out.parquet" / "_ingest_metadata.json").read_text()
        )
        assert meta["requested_source"] == "algolia"
        assert meta["effective_source"] == "firebase"
        assert meta["hn_live_source_fallback"] == "firebase"

        # Partition contains only the in-window story.
        parts = list((tmp_path / "out.parquet").glob("part-*.parquet"))
        df = pl.read_parquet(parts[0])
        assert len(df) == 1
        assert df["id"].to_list() == [42]


# --------------------------------------------------------------------------- #
# Firebase direct                                                             #
# --------------------------------------------------------------------------- #


class TestFirebaseDirect:
    def test_firebase_source_walks_items_and_stops_on_window(self, tmp_path):
        """HN_LIVE_SOURCE=firebase walks items until one predates the window."""
        now = datetime(2026, 4, 20, tzinfo=timezone.utc)
        from_epoch = int((now - timedelta(days=30)).timestamp())

        items = [
            # id=100 = maxitem
            {
                "id": 100,
                "type": "story",
                "title": "recent",
                "score": 20,
                "descendants": 2,
                "time": from_epoch + 100,
            },
            {
                "id": 99,
                "type": "comment",  # filtered out
                "time": from_epoch + 90,
            },
            {
                "id": 98,
                "type": "story",
                "title": "older",
                "score": 5,
                "descendants": 0,
                "time": from_epoch - 10,  # triggers break
            },
        ]
        sess = _session_with_responses(
            [
                _Resp(200, 100),  # maxitem
                _Resp(200, items[0]),
                _Resp(200, items[1]),
                _Resp(200, items[2]),
            ]
        )

        rc = hl.run(
            source="firebase",
            window_days=30,
            output_path=str(tmp_path / "out.parquet"),
            now=now,
            session=sess,
            max_items=100,
        )
        assert rc == 0
        parts = list((tmp_path / "out.parquet").glob("part-*.parquet"))
        df = pl.read_parquet(parts[0])
        assert df["id"].to_list() == [100]


# --------------------------------------------------------------------------- #
# Invalid source input                                                        #
# --------------------------------------------------------------------------- #


class TestInvalidSource:
    def test_invalid_source_returns_error(self, tmp_path):
        rc = hl.run(
            source="garbage",
            window_days=30,
            output_path=str(tmp_path / "out.parquet"),
            now=datetime(2026, 4, 20, tzinfo=timezone.utc),
            session=MagicMock(),
        )
        assert rc == 1


# --------------------------------------------------------------------------- #
# Helpers                                                                     #
# --------------------------------------------------------------------------- #


def _fake_write_coverage(cov_dir: Path):
    """Return a stand-in for _coverage.write_coverage that writes into cov_dir.

    The real function resolves paths relative to the pipeline data/ tree,
    which is project-wide state; for tests we want to inspect a local file.
    """
    def _fn(
        source,
        run_id,
        rows_ingested,
        entities_covered,
        observed_at_min,
        observed_at_max,
        coverage_dir=None,
    ):
        cov_dir.mkdir(parents=True, exist_ok=True)
        path = cov_dir / f"{source}.json"
        payload = {
            "source": source,
            "run_id": run_id,
            "rows_ingested": int(rows_ingested),
            "entities_covered": entities_covered,
            "observed_at_min": observed_at_min.isoformat() if observed_at_min else None,
            "observed_at_max": observed_at_max.isoformat() if observed_at_max else None,
        }
        path.write_text(json.dumps(payload))
        return path
    return _fn

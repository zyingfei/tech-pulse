#!/usr/bin/env python3
"""Ingest recent Hacker News stories from the live API (last 30 days).

Output layout
-------------
Writes to ``data/discussion_signals_live.parquet/part-<YYYYMMDD>.parquet``.
This is a SEPARATE directory from ``ingest_hn.py``'s
``data/discussion_signals.parquet/`` so the two ingests can run in parallel
without fighting over the same partition namespace — downstream readers
union them via ``_io_utils.load_parquet_any_union``.

Canonical schema matches ``ingest_hn.py``:
    id Int64, title Utf8, score Int64, timestamp Int64 (epoch seconds),
    comment_count Int64, date Date.

Two adapters
------------
``HN_LIVE_SOURCE=algolia`` (default)
    Pulls stories via ``hn.algolia.com/api/v1/search_by_date`` with
    ``numericFilters=created_at_i>EPOCH`` and paginates 1000/page until
    the window is exhausted.

``HN_LIVE_SOURCE=firebase``
    Walks item IDs backwards from ``/v0/maxitem.json`` using
    ``/v0/item/<id>.json``, stopping at the window start or at
    ``HN_FIREBASE_MAX_ITEMS`` (default 10000).

Auto-fallback: if the Algolia adapter sees 4xx (≠ 429) responses on 3
consecutive pages, we log ``hn_live_source_fallback=firebase`` into the
coverage record and switch to Firebase for the rest of the run.

Cache discipline
----------------
Every downloaded page (Algolia) or item (Firebase) is content-addressed
under ``$TECHPULSE_CACHE_ROOT/downloads/hn_algolia/`` or ``hn_firebase/``.
Re-runs without network access succeed entirely from cache.  The default
cache key for Algolia encodes the (from_epoch, to_epoch, page) tuple so
widening the window invalidates prior partial fetches.

Rate limiting
-------------
Self-throttled to 4 requests/second (250 ms between calls).  Retries on
HTTP 429 and 5xx use exponential backoff (1s → 2s → 4s → 8s, max 3
retries).  User-Agent identifies TechPulse so operators can reach us.
"""

from __future__ import annotations

import json
import os
import random
import shutil
import sys
import time
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from pathlib import Path

import polars as pl
import requests

from _coverage import write_coverage

# --------------------------------------------------------------------------- #
# Tunables                                                                    #
# --------------------------------------------------------------------------- #

USER_AGENT = "techpulse-pipeline/1.0 (+https://github.com/zyingfei/tech-pulse)"

# Polite self-throttle.  250 ms between requests keeps us under Algolia's
# undocumented-but-observable 5/s per-IP soft-limit with headroom.
THROTTLE_SECONDS = 0.25

# Retry backoff schedule for 429 / 5xx.  Attempt 1 waits 1s, attempt 2 waits
# 2s, attempt 3 waits 4s, attempt 4 waits 8s.  After this we surface the
# error so the caller can decide (Algolia persistent 4xx → Firebase fallback,
# Firebase persistent 4xx → skip the item).
RETRY_BACKOFFS = (1.0, 2.0, 4.0, 8.0)
MAX_RETRIES = 3  # plus the initial attempt

ALGOLIA_BASE = "https://hn.algolia.com/api/v1/search_by_date"
ALGOLIA_HITS_PER_PAGE = 1000
ALGOLIA_4XX_FALLBACK_THRESHOLD = 3
# Size of each hourly time-shard in seconds. Tests may monkeypatch to
# collapse sharding when asserting specific HTTP-call counts.
ALGOLIA_SHARD_SIZE_SECONDS = 3600

FIREBASE_BASE = "https://hacker-news.firebaseio.com/v0"
FIREBASE_DEFAULT_MAX_ITEMS = 10_000

DEFAULT_WINDOW_DAYS = 30
DEFAULT_OUTPUT_PATH = "data/discussion_signals_live.parquet"


# --------------------------------------------------------------------------- #
# Cache paths                                                                 #
# --------------------------------------------------------------------------- #


def _cache_root() -> Path:
    """Resolve the content-addressed cache root for this ingest.

    Mirrors the convention used by ``utils._resolve_cache_path``: honours
    ``TECHPULSE_CACHE_ROOT`` when set and falls back to a local ``.cache``
    tree for dev / test runs where the shared cache isn't mounted.
    """
    root = os.getenv("TECHPULSE_CACHE_ROOT")
    if root:
        return Path(root).expanduser() / "downloads"
    return Path(".cache") / "downloads"


def _algolia_cache_path(from_epoch: int, to_epoch: int, page: int) -> Path:
    return (
        _cache_root()
        / "hn_algolia"
        / f"{from_epoch}_{to_epoch}_p{page}.json"
    )


def _firebase_cache_path(item_id: int) -> Path:
    # Shard by id modulo 1000 so `ls` doesn't explode for 10k+ items.
    shard = item_id // 1000
    return _cache_root() / "hn_firebase" / f"shard-{shard:05d}" / f"{item_id}.json"


# --------------------------------------------------------------------------- #
# HTTP primitive                                                              #
# --------------------------------------------------------------------------- #


class PersistentClientError(Exception):
    """Raised when a 4xx response persists past retries.

    Carries the status code so the caller can distinguish 429 (already
    retried via backoff) from 4xx we treat as permanent for the caller's
    decision policy (Algolia 4xx → trigger Firebase fallback).
    """

    def __init__(self, status: int, url: str):
        super().__init__(f"HTTP {status} from {url}")
        self.status = status
        self.url = url


@dataclass
class HttpResult:
    """Typed result from ``_http_get_json``.

    ``data`` is None only when the fetch failed after retries — callers
    should inspect ``status`` to decide next steps.  Separating the two
    instead of raising unconditionally lets the Algolia paginator count
    consecutive 4xx failures without unwinding the run.
    """

    status: int
    data: dict | None
    from_cache: bool


def _sleep_throttle(last_request_ts: list[float]) -> None:
    """Sleep just enough to keep us under the throttle rate.

    ``last_request_ts`` is a 1-element list used as a mutable closure
    across calls; we don't use a module-level global because the tests
    interleave multiple independent paginations in one process and a
    global would leak throttle state between them.
    """
    if last_request_ts[0] == 0.0:
        return
    elapsed = time.monotonic() - last_request_ts[0]
    if elapsed < THROTTLE_SECONDS:
        time.sleep(THROTTLE_SECONDS - elapsed)


def _http_get_json(
    url: str,
    *,
    cache_path: Path,
    last_request_ts: list[float],
    session: requests.Session | None = None,
    force_refresh: bool = False,
) -> HttpResult:
    """GET a URL with retry/backoff, cache-first semantics, throttled.

    Cache hits bypass the network entirely — this is the "download-once"
    contract the pipeline promises.  On cache miss the request is retried
    up to ``MAX_RETRIES`` times for 429 / 5xx with exponential backoff;
    persistent 4xx raises ``PersistentClientError`` so the caller can
    decide (Algolia switches to Firebase; Firebase re-raises).
    """
    if not force_refresh and cache_path.exists() and cache_path.stat().st_size > 0:
        try:
            data = json.loads(cache_path.read_text())
        except (OSError, json.JSONDecodeError):
            # Corrupt cache entry — wipe it and re-fetch below.
            try:
                cache_path.unlink()
            except OSError:
                pass
        else:
            return HttpResult(status=200, data=data, from_cache=True)

    cache_path.parent.mkdir(parents=True, exist_ok=True)
    headers = {"User-Agent": USER_AGENT, "Accept": "application/json"}
    sess = session or requests

    last_status = 0
    for attempt in range(MAX_RETRIES + 1):
        _sleep_throttle(last_request_ts)
        last_request_ts[0] = time.monotonic()
        try:
            resp = sess.get(url, headers=headers, timeout=30)
        except requests.RequestException as exc:
            # Transient — back off and retry, otherwise raise after exhausting.
            if attempt >= MAX_RETRIES:
                raise
            wait = RETRY_BACKOFFS[min(attempt, len(RETRY_BACKOFFS) - 1)]
            # Jitter ±20 % so parallel workers don't synchronise their retry
            # storms against an already-stressed endpoint.
            wait *= 0.8 + random.random() * 0.4
            print(
                f"  [hn_live] network error {exc!r} — retrying in {wait:.1f}s",
                file=sys.stderr,
            )
            time.sleep(wait)
            continue

        last_status = resp.status_code
        if 200 <= resp.status_code < 300:
            try:
                payload = resp.json()
            except ValueError:
                # Body not JSON — treat as transient and retry.
                if attempt >= MAX_RETRIES:
                    raise PersistentClientError(
                        resp.status_code, url
                    )
                time.sleep(RETRY_BACKOFFS[min(attempt, len(RETRY_BACKOFFS) - 1)])
                continue
            try:
                cache_path.write_text(json.dumps(payload))
            except OSError as exc:
                print(
                    f"  [hn_live] warning: could not write cache {cache_path}: {exc}",
                    file=sys.stderr,
                )
            return HttpResult(status=resp.status_code, data=payload, from_cache=False)

        if resp.status_code == 429 or 500 <= resp.status_code < 600:
            if attempt >= MAX_RETRIES:
                # Exhausted — surface as persistent so caller can decide.
                raise PersistentClientError(resp.status_code, url)
            wait = RETRY_BACKOFFS[min(attempt, len(RETRY_BACKOFFS) - 1)]
            print(
                f"  [hn_live] HTTP {resp.status_code} — retry {attempt + 1}/"
                f"{MAX_RETRIES} in {wait:.1f}s",
                file=sys.stderr,
            )
            time.sleep(wait)
            continue

        # Any other 4xx: permanent.  Raise so the pagination loop can log,
        # count, and decide on fallback without silently re-fetching.
        raise PersistentClientError(resp.status_code, url)

    # Shouldn't be reachable — the loop always returns or raises.
    raise PersistentClientError(last_status, url)


# --------------------------------------------------------------------------- #
# Algolia adapter                                                             #
# --------------------------------------------------------------------------- #


def fetch_algolia(
    from_epoch: int,
    to_epoch: int,
    *,
    session: requests.Session | None = None,
) -> tuple[list[dict], bool]:
    """Fetch story hits from Algolia for the given epoch window.

    Algolia's HN search API has a **server-side cap of 1000 total hits
    per query** regardless of pagination (nbHits reports the true count
    but nbPages is clamped to 1). To drain a multi-day window we shard
    into hourly sub-windows and merge the results. HN produces ~80-120
    stories/hour so each hourly shard fits well under the 1000 cap with
    room for traffic spikes.

    Returns ``(rows, hit_4xx_ceiling)``.  The boolean flags whether we
    bailed out because of persistent 4xx responses — the caller uses
    this to decide on Firebase fallback.  Transient / non-4xx errors
    propagate up so operators see them.
    """
    rows: list[dict] = []
    last_request_ts = [0.0]
    consecutive_4xx_counter = [0]
    seen_ids: set[int] = set()  # dedup across shard boundaries

    # Clock-hour-aligned sub-windows. Two critical reasons:
    #  1. Stay under Algolia's 1000-hit-per-query server-side cap (HN averages
    #     ~80-120 stories/hour so one hour fits with headroom).
    #  2. Make the cache key stable day-over-day — a run at 09:07 and a run
    #     at 09:13 produce IDENTICAL hourly shard boundaries (both include
    #     the 08:00-09:00 shard, etc.). The per-shard cache (keyed on
    #     from_epoch,to_epoch,page) then hits on the overlapping hours and
    #     only genuinely-new hours are downloaded.
    # Shard size is module-level so tests can monkeypatch to collapse the
    # sharding (e.g. run a whole 30-day window in one shard for tests that
    # assert specific call counts).
    shard_size = ALGOLIA_SHARD_SIZE_SECONDS
    # Floor the window to the nearest clock-hour boundary. The final shard
    # may overshoot `to_epoch` slightly — Algolia filters will still only
    # return hits within [from,to) at the server side, so no bad rows leak,
    # but the shard cache key is stable.
    aligned_from = (from_epoch // shard_size) * shard_size
    aligned_to = ((to_epoch + shard_size - 1) // shard_size) * shard_size
    shard_starts = list(range(aligned_from, aligned_to, shard_size))
    if not shard_starts:
        shard_starts = [aligned_from]
    total_shards = len(shard_starts)
    print(
        f"  [hn_live] Algolia sharded fetch: {total_shards} hour-aligned shards "
        f"({from_epoch} → {to_epoch}; aligned {aligned_from} → {aligned_to})",
        file=sys.stderr,
    )

    for shard_idx, shard_from in enumerate(shard_starts):
        shard_to = shard_from + shard_size  # shard_to is always exactly one hour later
                                              # — makes (from,to,page) cache key deterministic
                                              # for every run that sees this shard.
        _, ceil_hit = _fetch_algolia_shard(
            shard_from, shard_to,
            shard_idx=shard_idx,
            last_request_ts=last_request_ts,
            consecutive_4xx_counter=consecutive_4xx_counter,
            seen_ids=seen_ids,
            rows_sink=rows,
            session=session,
        )
        if ceil_hit:
            return rows, True

    return rows, False


def _fetch_algolia_shard(
    from_epoch: int,
    to_epoch: int,
    *,
    shard_idx: int,
    last_request_ts: list[float],
    consecutive_4xx_counter: list[int],
    seen_ids: set[int],
    rows_sink: list[dict],
    session: requests.Session | None,
) -> tuple[list, bool]:
    """Fetch one time-shard's worth of Algolia hits; paginate within it.

    Returns ``([], hit_4xx_ceiling)`` — the first element is unused but
    the signature mirrors the legacy return for minimal churn. Appends
    to rows_sink in place.
    """
    page = 0

    while True:
        url = (
            f"{ALGOLIA_BASE}?tags=story"
            f"&numericFilters=created_at_i%3E{from_epoch},created_at_i%3C{to_epoch}"
            f"&hitsPerPage={ALGOLIA_HITS_PER_PAGE}"
            f"&page={page}"
        )
        cache_path = _algolia_cache_path(from_epoch, to_epoch, page)
        try:
            result = _http_get_json(
                url,
                cache_path=cache_path,
                last_request_ts=last_request_ts,
                session=session,
            )
        except PersistentClientError as exc:
            if exc.status == 429:
                print(
                    f"  [hn_live] Algolia 429 persisted shard={shard_idx} page={page} — "
                    "triggering fallback",
                    file=sys.stderr,
                )
                return [], True
            if 400 <= exc.status < 500:
                consecutive_4xx_counter[0] += 1
                print(
                    f"  [hn_live] Algolia 4xx ({exc.status}) shard={shard_idx} page={page} "
                    f"(consecutive={consecutive_4xx_counter[0]})",
                    file=sys.stderr,
                )
                if consecutive_4xx_counter[0] >= ALGOLIA_4XX_FALLBACK_THRESHOLD:
                    return [], True
                page += 1
                continue
            raise

        consecutive_4xx_counter[0] = 0
        hits = (result.data or {}).get("hits") or []
        for hit in hits:
            created_at_i = hit.get("created_at_i")
            object_id = hit.get("objectID")
            if created_at_i is None or object_id is None:
                continue
            try:
                item_id = int(object_id)
            except (TypeError, ValueError):
                continue
            if item_id in seen_ids:
                continue  # dedup across shard boundaries
            seen_ids.add(item_id)
            rows_sink.append(
                {
                    "id": item_id,
                    "title": hit.get("title") or "",
                    "score": int(hit.get("points") or 0),
                    "timestamp": int(created_at_i),
                    "comment_count": int(hit.get("num_comments") or 0),
                }
            )

        # Stop when a page returns fewer than a full page.
        if len(hits) < ALGOLIA_HITS_PER_PAGE:
            break
        page += 1

    return [], False


# --------------------------------------------------------------------------- #
# Firebase adapter                                                            #
# --------------------------------------------------------------------------- #


def fetch_firebase(
    from_epoch: int,
    *,
    max_items: int = FIREBASE_DEFAULT_MAX_ITEMS,
    session: requests.Session | None = None,
) -> list[dict]:
    """Walk HN Firebase backwards from maxitem until a story predates ``from_epoch``.

    We fetch every item in the descending id range, keep only story-like
    rows, and stop once we see an item with ``time < from_epoch`` OR
    ``max_items`` items have been processed.  Non-story items (comments,
    polls, jobs without title) are discarded post-fetch — we can't filter
    pre-fetch because Firebase doesn't expose type without the item body.
    """
    last_request_ts = [0.0]

    # Fetch current max item id.
    maxitem_path = _cache_root() / "hn_firebase" / "_maxitem.json"
    # Always re-fetch the pointer (it moves every few seconds) — but keep
    # a stale fallback in case the API is temporarily down.
    try:
        maxitem_result = _http_get_json(
            f"{FIREBASE_BASE}/maxitem.json",
            cache_path=maxitem_path,
            last_request_ts=last_request_ts,
            session=session,
            force_refresh=True,
        )
        max_id = int(maxitem_result.data) if maxitem_result.data is not None else None
    except PersistentClientError as exc:
        print(
            f"  [hn_live] Firebase maxitem failed ({exc}); falling back to cached value",
            file=sys.stderr,
        )
        if maxitem_path.exists():
            try:
                max_id = int(json.loads(maxitem_path.read_text()))
            except (OSError, ValueError, TypeError):
                raise
        else:
            raise

    if max_id is None:
        raise RuntimeError("Firebase maxitem returned null")

    rows: list[dict] = []
    fetched = 0
    for item_id in range(max_id, 0, -1):
        if fetched >= max_items:
            print(
                f"  [hn_live] Firebase hit max_items={max_items} before window boundary",
                file=sys.stderr,
            )
            break

        cache_path = _firebase_cache_path(item_id)
        try:
            result = _http_get_json(
                f"{FIREBASE_BASE}/item/{item_id}.json",
                cache_path=cache_path,
                last_request_ts=last_request_ts,
                session=session,
            )
        except PersistentClientError as exc:
            # Individual-item 4xx = deleted or withheld; skip and continue.
            print(
                f"  [hn_live] Firebase item {item_id} failed ({exc}); skipping",
                file=sys.stderr,
            )
            fetched += 1
            continue

        item = result.data
        fetched += 1
        if not item:
            continue
        time_s = item.get("time")
        if time_s is None:
            continue
        if time_s < from_epoch:
            # Items are strictly monotonically decreasing by time for a given
            # id direction — once we see one older than the window, we're done.
            break
        # Keep only stories.  We could widen to ask/show/job if needed later.
        if item.get("type") != "story":
            continue
        rows.append(
            {
                "id": int(item.get("id") or item_id),
                "title": item.get("title") or "",
                "score": int(item.get("score") or 0),
                "timestamp": int(time_s),
                "comment_count": int(item.get("descendants") or 0),
            }
        )

    return rows


# --------------------------------------------------------------------------- #
# Writer                                                                      #
# --------------------------------------------------------------------------- #


def write_partition(rows: list[dict], output_dir: Path, partition_tag: str) -> Path:
    """Write rows to ``output_dir/part-<tag>.parquet`` with canonical schema.

    Canonical schema matches ``ingest_hn.py`` so downstream readers that
    union the two directories (``_io_utils.load_parquet_any_union``) don't
    hit schema-mismatch errors at concat time.
    """
    output_dir.mkdir(parents=True, exist_ok=True)
    part_path = output_dir / f"part-{partition_tag}.parquet"
    if not rows:
        # Empty parquet so downstream readers don't fall back to a stale
        # partition.  Keep the schema consistent with non-empty flushes.
        df = pl.DataFrame(
            schema={
                "id": pl.Int64,
                "title": pl.Utf8,
                "score": pl.Int64,
                "timestamp": pl.Int64,
                "comment_count": pl.Int64,
                "date": pl.Date,
            }
        )
        df.write_parquet(part_path)
        return part_path

    df = pl.DataFrame(rows).select(
        [
            pl.col("id").cast(pl.Int64),
            pl.col("title").cast(pl.Utf8),
            pl.col("score").cast(pl.Int64),
            pl.col("timestamp").cast(pl.Int64),
            pl.col("comment_count").cast(pl.Int64),
        ]
    ).with_columns(
        pl.from_epoch("timestamp").cast(pl.Date).alias("date")
    )
    df.write_parquet(part_path)
    return part_path


def _epoch_to_utc(ts: int | None) -> datetime | None:
    if ts is None:
        return None
    return datetime.fromtimestamp(int(ts), tz=timezone.utc)


# --------------------------------------------------------------------------- #
# Main                                                                        #
# --------------------------------------------------------------------------- #


def run(
    *,
    source: str | None = None,
    window_days: int | None = None,
    output_path: str | None = None,
    now: datetime | None = None,
    session: requests.Session | None = None,
    max_items: int | None = None,
) -> int:
    """Run the live HN ingest.

    Exposed as a function (not just a ``main`` that reads os.environ) so
    tests can pin the window / source / output without subprocess
    plumbing.  Returns a process-style exit code.
    """
    source = (source or os.getenv("HN_LIVE_SOURCE") or "algolia").lower()
    if source not in {"algolia", "firebase"}:
        print(
            f"ERROR: invalid HN_LIVE_SOURCE={source!r} "
            "(expected 'algolia' or 'firebase')",
            file=sys.stderr,
        )
        return 1

    window_days = window_days or int(os.getenv("HN_LIVE_WINDOW_DAYS", DEFAULT_WINDOW_DAYS))
    output_path = output_path or os.getenv("OUTPUT_PATH", DEFAULT_OUTPUT_PATH)
    output_dir = Path(output_path)
    now = now or datetime.now(timezone.utc)
    from_dt = now - timedelta(days=window_days)
    from_epoch = int(from_dt.timestamp())
    to_epoch = int(now.timestamp())
    max_items = max_items or int(
        os.getenv("HN_FIREBASE_MAX_ITEMS", FIREBASE_DEFAULT_MAX_ITEMS)
    )

    print(
        f"[hn_live] source={source} window={window_days}d "
        f"from={from_dt.isoformat()} to={now.isoformat()}"
    )

    # Clean prior partitions from a previous run so we don't union stale
    # rows with fresh ones — the filename scheme is date-based, so a
    # yesterday's partition would otherwise linger.
    if output_dir.exists():
        if output_dir.is_file():
            output_dir.unlink()
        else:
            shutil.rmtree(output_dir)
    output_dir.mkdir(parents=True, exist_ok=True)

    rows: list[dict] = []
    effective_source = source
    fallback_triggered = False

    if source == "algolia":
        algolia_rows, fallback = fetch_algolia(
            from_epoch, to_epoch, session=session
        )
        rows = algolia_rows
        if fallback:
            fallback_triggered = True
            effective_source = "firebase"
            print(
                "[hn_live] Algolia fallback triggered — switching to Firebase",
                file=sys.stderr,
            )
            fb_rows = fetch_firebase(
                from_epoch, max_items=max_items, session=session
            )
            # Dedup by id — Algolia partial + Firebase overlap is expected.
            seen = {r["id"] for r in rows}
            for r in fb_rows:
                if r["id"] not in seen:
                    rows.append(r)
                    seen.add(r["id"])
    else:
        rows = fetch_firebase(
            from_epoch, max_items=max_items, session=session
        )

    # Further enforce the window — Algolia sometimes returns stories a few
    # seconds outside the inclusive filter due to its indexing lag.
    rows = [r for r in rows if from_epoch <= r["timestamp"] <= to_epoch]

    partition_tag = now.strftime("%Y%m%d")
    part_path = write_partition(rows, output_dir, partition_tag)
    print(f"[hn_live] wrote {len(rows)} rows to {part_path}")

    ts_min: int | None = min((r["timestamp"] for r in rows), default=None)
    ts_max: int | None = max((r["timestamp"] for r in rows), default=None)

    try:
        write_coverage(
            source="hn_live",
            run_id=os.getenv("PIPELINE_RUN_ID"),
            rows_ingested=len(rows),
            entities_covered=None,
            observed_at_min=_epoch_to_utc(ts_min),
            observed_at_max=_epoch_to_utc(ts_max),
        )
    except Exception as exc:  # noqa: BLE001
        print(f"[hn_live] WARNING: coverage write failed: {exc}", file=sys.stderr)

    # Side-channel metadata: write the effective source + fallback flag
    # next to coverage so the D-stream BDD can assert on it without
    # needing to grep process logs.  Intentionally separate from the
    # coverage schema so the coverage gate parser doesn't break.
    meta_path = output_dir / "_ingest_metadata.json"
    try:
        meta_path.write_text(
            json.dumps(
                {
                    "requested_source": source,
                    "effective_source": effective_source,
                    "hn_live_source_fallback": "firebase" if fallback_triggered else None,
                    "from_epoch": from_epoch,
                    "to_epoch": to_epoch,
                    "rows": len(rows),
                },
                indent=2,
            )
        )
    except OSError as exc:
        print(
            f"[hn_live] WARNING: could not write metadata {meta_path}: {exc}",
            file=sys.stderr,
        )

    return 0


def main() -> int:
    return run()


if __name__ == "__main__":
    sys.exit(main())

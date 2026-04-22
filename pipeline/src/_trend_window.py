"""Shared helpers for resolving a robust anchor timestamp on ``trend_metric``.

A naive ``SELECT MAX(timestamp) FROM trend_metric`` is poisoned by isolated
future-dated buckets (e.g. the single-hour GH Archive ingest at 2025-04-17 sits
~22 months ahead of the HN tail near mid-2023). Anchoring either a label
window or a feature window on that outlier lands inside a data void, causing
every label/feature to collapse to zero.

Both ``build_training_labels.py`` and ``compute_trend_features.py`` need the
same defensive anchor logic, so it lives here as a shared helper rather than
being duplicated across sibling modules in ``pipeline/src/``.
"""

from __future__ import annotations

from collections.abc import Sequence
from datetime import datetime, timezone


# Default anchor-eligible metric types. Only true time-series sources belong
# here — snapshot-shaped data (e.g. gh_hourly_activity, live in
# entity_snapshot_signal now) must NOT participate in the density check,
# otherwise a single dense-per-run snapshot could anchor the label window.
# Keep this list minimal; add new sources only after vetting via
# docs/architecture/signal_sources.md.
DEFAULT_ANCHOR_METRIC_TYPES: tuple[str, ...] = ("hn_mentions",)


def find_effective_data_max(
    conn,
    label_window_days: int,
    min_preceding_rows: int = 100,
    metric_types: Sequence[str] | None = None,
    min_distinct_buckets: int = 2,
) -> datetime | None:
    """Return the most-recent trend_metric timestamp surrounded by real signal.

    Naive MAX(timestamp) is poisoned by isolated future-dated buckets (e.g.
    the single-hour GH Archive ingest at 2025-04-17 sits ~22 months ahead
    of the HN tail at mid-2023). Anchoring the label window there puts the
    cutoff in a data gap and every label collapses to zero.

    Defense: restrict the scan to ``metric_types`` (default: HN only), and
    require the preceding ``label_window_days`` to contain at least
    ``min_preceding_rows`` rows AND span at least ``min_distinct_buckets``
    distinct timestamps. Row-count alone is not enough — a single timestamp
    with many entities should not count as "dense time series".

    Default ``min_distinct_buckets=2`` is calibrated for weekly bucketing:
    a 14-day label window fits at most 2 weekly buckets, so requiring 3+
    would reject every otherwise-valid anchor. 2 still excludes the single
    outlier case, which is the failure mode this helper exists to prevent.
    Callers with daily-bucketed sources may pass a higher value.
    """
    allowed = tuple(metric_types) if metric_types is not None else DEFAULT_ANCHOR_METRIC_TYPES
    if not allowed:
        raise ValueError("metric_types must not be empty")

    with conn.cursor() as cur:
        cur.execute(
            """
            WITH buckets AS (
                SELECT timestamp AS ts
                FROM trend_metric
                WHERE metric_type = ANY(%s::text[])
                GROUP BY timestamp
            )
            SELECT MAX(b.ts)
            FROM buckets b
            WHERE (
                SELECT COUNT(*) FROM trend_metric t
                WHERE t.metric_type = ANY(%s::text[])
                  AND t.timestamp >= b.ts - (%s * interval '1 day')
                  AND t.timestamp <  b.ts
            ) >= %s
            AND (
                SELECT COUNT(DISTINCT t.timestamp) FROM trend_metric t
                WHERE t.metric_type = ANY(%s::text[])
                  AND t.timestamp >= b.ts - (%s * interval '1 day')
                  AND t.timestamp <  b.ts
            ) >= %s
            """,
            (
                list(allowed),
                list(allowed),
                label_window_days,
                min_preceding_rows,
                list(allowed),
                label_window_days,
                min_distinct_buckets,
            ),
        )
        row = cur.fetchone()
    if not row or not row[0]:
        return None
    eff_max = row[0]
    if eff_max.tzinfo is None:
        eff_max = eff_max.replace(tzinfo=timezone.utc)
    return eff_max

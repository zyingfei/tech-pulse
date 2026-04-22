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

from datetime import datetime, timezone


def find_effective_data_max(
    conn,
    label_window_days: int,
    min_preceding_rows: int = 100,
) -> datetime | None:
    # A naive MAX(timestamp) is poisoned by isolated future-dated buckets
    # (e.g. the single-hour GH Archive ingest 2025-04-17 sits ~22 months
    # ahead of the HN tail at mid-2023). Anchoring the label window there
    # puts cutoff inside a data gap and every label collapses to zero.
    # Require the preceding label_window_days to hold ≥ min_preceding_rows
    # so the anchor is surrounded by real signal.
    with conn.cursor() as cur:
        cur.execute(
            """
            WITH buckets AS (
                SELECT timestamp AS ts
                FROM trend_metric
                GROUP BY timestamp
            )
            SELECT MAX(b.ts)
            FROM buckets b
            WHERE (
                SELECT COUNT(*) FROM trend_metric t
                WHERE t.timestamp >= b.ts - (%s * interval '1 day')
                  AND t.timestamp <  b.ts
            ) >= %s
            """,
            (label_window_days, min_preceding_rows),
        )
        row = cur.fetchone()
    if not row or not row[0]:
        return None
    eff_max = row[0]
    if eff_max.tzinfo is None:
        eff_max = eff_max.replace(tzinfo=timezone.utc)
    return eff_max

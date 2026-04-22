"""I/O helpers for the pipeline — mainly single-file-vs-partitioned-directory reads."""
from __future__ import annotations

from pathlib import Path

import polars as pl


def load_parquet_any(path: str | Path) -> pl.DataFrame:
    """Read a parquet source that may be either a single file or a directory of parts.

    Intended to let writers switch between the two layouts without forcing
    readers to change. Older ingests produce ``<name>.parquet`` (single file);
    newer chunked ingests produce ``<name>.parquet/part-N.parquet`` (directory).
    Polars accepts glob patterns, so we hand it the directory glob when the
    path is a directory.
    """
    p = Path(path)
    if p.is_dir():
        glob = str(p / "part-*.parquet")
        return pl.read_parquet(glob)
    return pl.read_parquet(p)

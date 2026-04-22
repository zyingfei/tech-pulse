"""I/O helpers for the pipeline — mainly single-file-vs-partitioned-directory reads."""
from __future__ import annotations

from pathlib import Path

import polars as pl


class EmptyParquetError(FileNotFoundError):
    """Raised when ``load_parquet_any`` is pointed at nothing readable.

    Separate from a plain ``FileNotFoundError`` so callers can distinguish
    "path never existed" from "directory is empty / has no parts yet".
    """


def load_parquet_any(path: str | Path) -> pl.DataFrame:
    """Read a parquet source that may be either a single file or a directory of parts.

    Intended to let writers switch between the two layouts without forcing
    readers to change. Older ingests produce ``<name>.parquet`` (single file);
    newer chunked ingests produce ``<name>.parquet/part-N.parquet`` (directory).
    Polars accepts glob patterns, so we hand it the directory glob when the
    path is a directory.

    Raises :class:`EmptyParquetError` when the directory exists but has no
    ``part-*.parquet`` files (a fresh run before any ingest flushed, or a
    source that legitimately produced zero rows). Callers should catch it
    and either skip their downstream step or produce an empty result with
    a known schema — do NOT let the cryptic Polars "no files matched" bubble
    up as a hard pipeline failure.
    """
    p = Path(path)
    if p.is_dir():
        parts = sorted(p.glob("part-*.parquet"))
        if not parts:
            raise EmptyParquetError(
                f"{p} is a directory but contains no part-*.parquet files"
            )
        glob = str(p / "part-*.parquet")
        return pl.read_parquet(glob)
    return pl.read_parquet(p)

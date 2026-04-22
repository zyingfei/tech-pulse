"""I/O helpers for the pipeline — mainly single-file-vs-partitioned-directory reads."""
from __future__ import annotations

from pathlib import Path
from typing import Iterable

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


def load_parquet_any_union(
    paths: Iterable[str | Path],
) -> pl.DataFrame:
    """Read multiple parquet sources and vertically concatenate them.

    Accepts any mix of single-file and partitioned-directory layouts.
    Each path is attempted via :func:`load_parquet_any` independently; a
    missing or empty source is skipped (logged at caller discretion) as
    long as at least one source has data.

    The concatenation uses ``how='diagonal_relaxed'`` so slightly
    different schemas across paths (e.g. live HN vs historical HN, where
    one has extra columns like ``url``) don't abort — missing columns
    become null for the shorter-schema rows.  If ALL paths are empty or
    missing we raise :class:`EmptyParquetError` so callers distinguish
    "wired up incorrectly" from "legitimately no data yet".
    """
    frames: list[pl.DataFrame] = []
    errors: list[str] = []
    paths_list = [Path(p) for p in paths]
    for p in paths_list:
        try:
            df = load_parquet_any(p)
        except EmptyParquetError as exc:
            errors.append(f"{p}: empty ({exc})")
            continue
        except FileNotFoundError as exc:
            errors.append(f"{p}: missing ({exc})")
            continue
        except Exception as exc:  # noqa: BLE001
            # Anything else (Polars ComputeError on corrupt parquet, etc.)
            # — surface the path so the operator can find the bad file.
            errors.append(f"{p}: {type(exc).__name__}: {exc}")
            continue
        frames.append(df)

    if not frames:
        raise EmptyParquetError(
            "no readable parquet sources among "
            + ", ".join(str(p) for p in paths_list)
            + (f" ({'; '.join(errors)})" if errors else "")
        )

    if len(frames) == 1:
        return frames[0]
    return pl.concat(frames, how="diagonal_relaxed")

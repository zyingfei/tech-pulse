#!/usr/bin/env python3
"""
Ingest Hacker News posts from HuggingFace and output discussion_signals.parquet.

Streams the HF dataset row-by-row and flushes fixed-size chunks as
partitioned parquet files under ``<output_path>/part-NNNN.parquet``. This
avoids buffering the full ~40M-row dataset in memory (which OOMed around
4M rows with the prior buffer-all pattern and forced a MAX_ROWS cap of
100k). Downstream readers use ``_io_utils.load_parquet_any`` to handle
both the partitioned-directory and legacy single-file layouts.
"""

import os
import shutil
import sys
from datetime import datetime, timezone
from pathlib import Path

import polars as pl
from datasets import load_dataset

from _coverage import write_coverage

# Configuration
CONFIG = {
    "dataset_name": os.getenv("HN_DATASET", "julien040/hacker-news-posts"),
    "split": "train",
    "output_path": os.getenv("OUTPUT_PATH", "data/discussion_signals.parquet"),
    "max_rows": int(os.getenv("MAX_ROWS", "0")),  # 0 = unbounded
    "chunk_size": int(os.getenv("HN_CHUNK_SIZE", "200000")),
}


def _write_chunk(
    output_dir: Path, chunk_idx: int, rows: list[dict]
) -> tuple[int, int | None, int | None]:
    """Build a DataFrame from the chunk, write part-N.parquet.

    Returns ``(rows_written, min_timestamp_epoch, max_timestamp_epoch)``.
    Min/max are captured per chunk so the caller can fold them into
    running aggregates without reloading the full dataset after write.
    """
    df = pl.DataFrame(rows)
    # Project to canonical schema — same shape as pre-slice version.
    # julien040 schema: id, title, url, score, time, comments, author
    df = df.select([
        pl.col("id").cast(pl.Int64),
        pl.col("title"),
        pl.col("score").cast(pl.Int64),
        pl.col("time").alias("timestamp"),
        pl.col("comments").alias("comment_count").cast(pl.Int64),
    ]).with_columns(
        pl.from_epoch("timestamp").cast(pl.Date).alias("date")
    )
    part_path = output_dir / f"part-{chunk_idx:04d}.parquet"
    df.write_parquet(part_path)
    n = len(df)
    if n == 0:
        return (0, None, None)
    ts_col = df["timestamp"]
    return (n, ts_col.min(), ts_col.max())


def main() -> int:
    dataset_name = CONFIG["dataset_name"]
    output_path = Path(CONFIG["output_path"])
    max_rows = CONFIG["max_rows"]  # 0 means unbounded
    chunk_size = CONFIG["chunk_size"]

    # Output goes to a directory of partitions: data/discussion_signals.parquet/part-*.parquet
    output_dir = output_path  # already named *.parquet but we treat it as a dir now
    # Clean prior partitions so we don't double-count if a previous run used different chunking.
    if output_dir.exists():
        if output_dir.is_file():
            # Legacy single-file layout — move it aside so the dir can be created.
            output_dir.unlink()
        else:
            shutil.rmtree(output_dir)
    output_dir.mkdir(parents=True, exist_ok=True)

    print(f"Loading HN dataset: {dataset_name} (streaming)")
    try:
        dataset = load_dataset(dataset_name, split=CONFIG["split"], streaming=True)
    except Exception as e:
        print(f"ERROR: Failed to load dataset '{dataset_name}': {e}", file=sys.stderr)
        return 1

    buffer: list[dict] = []
    chunk_idx = 0
    total_rows = 0
    # Fold per-chunk min/max into running aggregates so we never need to
    # re-read the full partitioned dataset after flushing (previously that
    # happened via load_parquet_any() in the coverage block, defeating the
    # streaming goal for a 40M-row dataset).
    running_min_ts: int | None = None
    running_max_ts: int | None = None

    def _fold(chunk_min: int | None, chunk_max: int | None) -> None:
        nonlocal running_min_ts, running_max_ts
        if chunk_min is not None:
            running_min_ts = chunk_min if running_min_ts is None else min(running_min_ts, chunk_min)
        if chunk_max is not None:
            running_max_ts = chunk_max if running_max_ts is None else max(running_max_ts, chunk_max)

    try:
        for i, row in enumerate(dataset):
            if max_rows > 0 and i >= max_rows:
                break
            buffer.append(row)
            if len(buffer) >= chunk_size:
                n, cmin, cmax = _write_chunk(output_dir, chunk_idx, buffer)
                total_rows += n
                _fold(cmin, cmax)
                print(f"[hn] flushed chunk {chunk_idx} ({len(buffer)} rows, total {total_rows})")
                buffer.clear()
                chunk_idx += 1
    except Exception as e:
        print(f"ERROR: Failed while streaming dataset '{dataset_name}': {e}", file=sys.stderr)
        return 1

    if buffer:
        n, cmin, cmax = _write_chunk(output_dir, chunk_idx, buffer)
        total_rows += n
        _fold(cmin, cmax)
        print(f"[hn] flushed final chunk {chunk_idx} ({len(buffer)} rows, total {total_rows})")
        chunk_idx += 1

    print(f"✅ Wrote {chunk_idx} partition(s), {total_rows} total rows to {output_dir}")

    # Additive: per-source coverage JSON.  Failures here must not break the
    # ingest — the coverage gate will catch missing/empty coverage separately.
    try:
        min_ts = (
            datetime.fromtimestamp(int(running_min_ts), tz=timezone.utc)
            if running_min_ts is not None else None
        )
        max_ts = (
            datetime.fromtimestamp(int(running_max_ts), tz=timezone.utc)
            if running_max_ts is not None else None
        )
        write_coverage(
            source="hn",
            run_id=os.getenv("PIPELINE_RUN_ID"),
            rows_ingested=total_rows,
            entities_covered=None,  # computed downstream in compute_mention_signals
            observed_at_min=min_ts,
            observed_at_max=max_ts,
        )
    except Exception as e:
        print(f"[hn] WARNING: coverage write failed: {e}", file=sys.stderr)

    return 0


if __name__ == "__main__":
    # Use os._exit to avoid the HF streaming thread teardown race
    rc = main()
    os._exit(rc)

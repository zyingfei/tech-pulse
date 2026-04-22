"""Unit tests for _io_utils.load_parquet_any — single file vs directory of parts."""

from __future__ import annotations

import sys
import tempfile
from pathlib import Path

import polars as pl

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from _io_utils import EmptyParquetError, load_parquet_any  # noqa: E402


class TestLoadParquetAny:
    def test_single_file(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "single.parquet"
            pl.DataFrame({"x": [1, 2, 3]}).write_parquet(path)
            df = load_parquet_any(path)
            assert df.sort("x")["x"].to_list() == [1, 2, 3]

    def test_directory_of_parts(self):
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "multi.parquet"
            out.mkdir()
            pl.DataFrame({"x": [1, 2]}).write_parquet(out / "part-0000.parquet")
            pl.DataFrame({"x": [3, 4, 5]}).write_parquet(out / "part-0001.parquet")
            df = load_parquet_any(out)
            assert sorted(df["x"].to_list()) == [1, 2, 3, 4, 5]

    def test_empty_directory_raises(self):
        # A directory that exists but holds no part-*.parquet files should
        # raise EmptyParquetError (subclass of FileNotFoundError) so callers
        # can distinguish "legitimately empty ingest" from "path missing".
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "empty.parquet"
            out.mkdir()
            try:
                load_parquet_any(out)
            except EmptyParquetError:
                pass
            else:
                raise AssertionError("Expected EmptyParquetError for empty directory")

    def test_missing_path_raises(self):
        with tempfile.TemporaryDirectory() as tmp:
            missing = Path(tmp) / "does-not-exist.parquet"
            try:
                load_parquet_any(missing)
            except Exception:  # polars raises its own ComputeError; acceptable
                pass
            else:
                raise AssertionError("Expected an error for missing path")

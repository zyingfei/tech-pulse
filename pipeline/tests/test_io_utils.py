"""Unit tests for _io_utils.load_parquet_any — single file vs directory of parts."""

from __future__ import annotations

import sys
import tempfile
from pathlib import Path

import polars as pl
import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from _io_utils import (  # noqa: E402
    EmptyParquetError,
    load_parquet_any,
    load_parquet_any_union,
)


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


class TestLoadParquetAnyUnion:
    """B2: reader-side union across multiple parquet sources (HN historical + live)."""

    def test_two_directories_concatenated(self):
        """Both dirs have rows → union returns all rows."""
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            d1 = base / "hist.parquet"
            d2 = base / "live.parquet"
            d1.mkdir()
            d2.mkdir()
            pl.DataFrame({"x": [1, 2]}).write_parquet(d1 / "part-0000.parquet")
            pl.DataFrame({"x": [3, 4, 5]}).write_parquet(d2 / "part-0000.parquet")

            df = load_parquet_any_union([d1, d2])
            assert sorted(df["x"].to_list()) == [1, 2, 3, 4, 5]

    def test_one_dir_one_file_mixed_layout(self):
        """Accepts any mix of directory-of-parts + single-file layouts."""
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            d = base / "partitioned.parquet"
            d.mkdir()
            pl.DataFrame({"x": [10, 20]}).write_parquet(d / "part-0000.parquet")
            f = base / "single.parquet"
            pl.DataFrame({"x": [30]}).write_parquet(f)

            df = load_parquet_any_union([d, f])
            assert sorted(df["x"].to_list()) == [10, 20, 30]

    def test_all_empty_raises(self):
        """Every path empty/missing → raise EmptyParquetError.

        Callers depend on this to distinguish "pipeline wired up but no
        data yet" from "accidentally hit a path with data" — no silent
        empty DataFrames.
        """
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            d1 = base / "e1.parquet"
            d2 = base / "e2.parquet"
            d1.mkdir()
            d2.mkdir()
            with pytest.raises(EmptyParquetError):
                load_parquet_any_union([d1, d2])

    def test_one_empty_one_populated_returns_populated(self):
        """A missing/empty path alongside a populated one is NOT an error —
        degrades gracefully to whatever actually has data."""
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            empty = base / "empty.parquet"
            empty.mkdir()  # exists but no parts
            populated = base / "populated.parquet"
            populated.mkdir()
            pl.DataFrame({"x": [7, 8]}).write_parquet(populated / "part-0000.parquet")

            df = load_parquet_any_union([empty, populated])
            assert sorted(df["x"].to_list()) == [7, 8]

    def test_missing_path_alongside_populated_is_not_fatal(self):
        """Path that never existed + populated → returns populated data."""
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            missing = base / "never-existed.parquet"
            populated = base / "p.parquet"
            populated.mkdir()
            pl.DataFrame({"x": [9]}).write_parquet(populated / "part-0000.parquet")

            df = load_parquet_any_union([missing, populated])
            assert df["x"].to_list() == [9]

    def test_mixed_schemas_diagonal_concat(self):
        """Live ingest may have extra columns the historical one lacks
        (e.g. url).  diagonal_relaxed concat fills missing columns with null
        rather than aborting."""
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            a = base / "a.parquet"
            b = base / "b.parquet"
            pl.DataFrame({"x": [1, 2]}).write_parquet(a)
            pl.DataFrame({"x": [3], "extra": ["note"]}).write_parquet(b)

            df = load_parquet_any_union([a, b])
            assert set(df.columns) >= {"x", "extra"}
            assert sorted(df["x"].to_list()) == [1, 2, 3]

    def test_single_source_behaves_like_load_parquet_any(self):
        with tempfile.TemporaryDirectory() as tmp:
            f = Path(tmp) / "one.parquet"
            pl.DataFrame({"x": [1, 2, 3]}).write_parquet(f)
            df = load_parquet_any_union([f])
            assert sorted(df["x"].to_list()) == [1, 2, 3]

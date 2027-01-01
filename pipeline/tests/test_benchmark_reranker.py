"""The reranking benchmark must use identical pools and never credit partial names."""

import csv
import json
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))
import benchmark_reranker as bench


def test_exact_metrics_and_cutoffs():
    truth = [{"expected_canonical_name": "Cloud", "relevance": "5"}]
    miss = {"canonical_name": "C"}
    hit = {"canonical_name": " cloud "}
    metrics = bench.exact_metrics([miss, hit, hit], truth)
    assert metrics["ndcg@10"] == pytest.approx(1 / bench.math.log2(3))
    assert metrics["mrr"] == 0.5
    assert metrics["recall@10"] == 1.0
    tail = bench.exact_metrics([miss] * 10 + [hit], truth)
    assert tail["mrr"] == 1 / 11
    assert tail["mrr@10"] == tail["ndcg@10"] == tail["recall@10"] == 0.0


def test_replay_only_calls_chosen_split_and_preserves_ties(tmp_path, monkeypatch):
    monkeypatch.setattr(bench, "DATA", tmp_path)
    (tmp_path / "queries.csv").write_text("query,split\nq,train\nlocked,test\n")
    (tmp_path / "ground_truth.csv").write_text(
        "query,expected_canonical_name,relevance\nq,B,5\n"
    )
    active = tmp_path / "active.csv"
    active.write_text(
        "query,scorer,rank,canonical_name\nq,active,2,B\nq,active,1,A\n"
        "q,shadow,1,C\nlocked,active,1,X\n"
    )
    seen = []

    def fake_score(endpoint, query, names):
        seen.append((query, names))
        return [1, 1]

    monkeypatch.setattr(bench, "score", fake_score)
    result = bench.replay(active, "train", "", tmp_path)
    assert seen[1:] == [("q", ["A", "B"])]
    assert result["exact"]["active"] == result["exact"]["reranked"]
    with (tmp_path / "train.csv").open() as f:
        assert len(list(csv.DictReader(f))) == 1
    assert bench.latency(list(range(1, 101)))["p95_ms"] == 95


def test_semantic_replay_blends_and_asks_the_suggested_question(tmp_path, monkeypatch):
    monkeypatch.setattr(bench, "DATA", tmp_path)
    (tmp_path / "queries.csv").write_text("query,split\nq,train\n")
    (tmp_path / "ground_truth.csv").write_text(
        "query,expected_canonical_name,relevance\nq,n1,5\n"
    )
    names = [f"n{i}" for i in range(50)]
    run = {
        "query": "q",
        "names": names,
        "elapsedMs": 1.0,
        "texts": [f"{n}: text" for n in names],
        # n1 trails n0 slightly; everything else is far behind.
        "scores": [1.0, 0.99] + [0.1] * 48,
        "rerankQuery": "what it does",
    }
    order = tmp_path / "order.json"
    order.write_text(json.dumps([run]))
    seen = []

    def fake_score(endpoint, query, texts):
        seen.append((query, texts))
        return [0.0, 1.0] + [0.5] * (len(texts) - 2)

    monkeypatch.setattr(bench, "score", fake_score)
    result = bench.replay(None, "train", "", tmp_path / "out", order)
    assert seen[1] == ("what it does", run["texts"])
    assert result["exact"]["active"]["mrr_mean"] == 0.5
    assert result["exact"]["reranked"]["mrr_mean"] == 1.0


def test_blend_ignores_logit_scale():
    first = [0.5, 0.45, 0.1]
    small, large = bench.blend(first, [0, 1, 2]), bench.blend(first, [0, 100, 200])
    assert small == pytest.approx(large, abs=1e-5)
    assert bench.blend(first, [3, 3, 3]) == pytest.approx(first)


@pytest.mark.parametrize("scores", [[1], [None, 2], [1, float("nan")], [False, 1]])
def test_rejects_invalid_scores(monkeypatch, scores):
    from io import BytesIO

    monkeypatch.setattr(
        bench,
        "urlopen",
        lambda *a, **kw: BytesIO(json.dumps({"scores": scores}).encode()),
    )
    with pytest.raises(ValueError):
        bench.score("http://localhost", "q", ["a", "b"])

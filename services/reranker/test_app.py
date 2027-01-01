import os
from pathlib import Path

import numpy as np
import pytest
from pydantic import ValidationError

from app import Batch, CrossEncoder, InstructionReranker, app, available, load, rerank


def test_limits_and_whitespace():
    for query, names in [
        (" ", ["A", "B"]),
        ("a" * 513, ["A", "B"]),
        ("q", ["A"]),
        ("q", ["A"] * 51),
        ("q", [" ", "B"]),
        ("q", ["A", "x" * 257]),
    ]:
        with pytest.raises(ValidationError):
            Batch(query=query, names=names)
    assert Batch(query=" q ", names=[" A", "B "]).names == ["A", "B"]


def test_load_shedding_and_cleanup(monkeypatch):
    from fastapi import HTTPException
    from unittest.mock import Mock

    batch = Batch(query="q", names=["A", "B"])
    model = Mock()
    model.score.side_effect = [ValueError(), [2.0, 1.0]]
    monkeypatch.setattr(app.state, "model", model, raising=False)
    with available, pytest.raises(HTTPException) as error:
        rerank(batch)
    assert error.value.status_code == 503
    with pytest.raises(ValueError):
        rerank(batch)
    assert rerank(batch) == {"scores": [2.0, 1.0]}


def test_pairs_are_joint_and_outputs_are_checked():
    from unittest.mock import Mock

    encoder = CrossEncoder.__new__(CrossEncoder)
    encoder.tokenizer = Mock()
    encoder.tokenizer.encode_batch.return_value = [
        Mock(ids=[1, 2], attention_mask=[1, 1]),
        Mock(ids=[1, 0], attention_mask=[1, 0]),
    ]
    encoder.session = Mock()
    encoder.session.run.side_effect = [
        [np.array(values)] for values in ([[1], [2]], [1], [0, np.nan])
    ]
    batch = Batch(query="q", names=["A", "B"])
    assert encoder.score(batch) == [1, 2]
    encoder.tokenizer.encode_batch.assert_called_once_with([("q", "A"), ("q", "B")])
    for _ in range(2):
        with pytest.raises(ValueError):
            encoder.score(batch)


def test_reused_prefix_gives_the_scores_of_a_full_read(tmp_path):
    """A tiny random model: scoring in a batch after a cached prefix equals one long input."""
    torch = pytest.importorskip("torch")
    transformers = pytest.importorskip("transformers")
    from tokenizers import Tokenizer, models, pre_tokenizers

    words = ["[UNK]", "yes", "no", "Kafka", "queue", "log", "broker", "for", "streams"]
    tokenizer = Tokenizer(
        models.WordLevel({w: i for i, w in enumerate(words)}, unk_token="[UNK]")
    )
    tokenizer.pre_tokenizer = pre_tokenizers.Whitespace()
    tokenizer.save(str(tmp_path / "tokenizer.json"))
    torch.manual_seed(0)
    transformers.Qwen3ForCausalLM(
        transformers.Qwen3Config(
            vocab_size=len(words),
            hidden_size=32,
            intermediate_size=32,
            num_hidden_layers=2,
            num_attention_heads=2,
            num_key_value_heads=1,
            head_dim=16,
        )
    ).save_pretrained(tmp_path)
    os.environ["RERANKER_DTYPE"] = "float32"
    try:
        model = load(tmp_path)
    finally:
        del os.environ["RERANKER_DTYPE"]
    assert isinstance(model, InstructionReranker)
    model.BATCH = 2
    names = ["Kafka streams for log", "queue", "broker for log"]
    scores = model.score(Batch(query="Kafka queue", names=names))

    full = transformers.AutoModelForCausalLM.from_pretrained(tmp_path).eval()
    for name, score in zip(names, scores):
        text = (
            f"<|im_start|>system\n{model.SYSTEM}<|im_end|>\n<|im_start|>user\n"
            f"<Instruct>: {model.INSTRUCTION}\n<Query>: Kafka queue\n<Document>: {name}"
        )
        ids = tokenizer.encode(text).ids + model.suffix
        with torch.inference_mode():
            last = full(torch.tensor([ids])).logits[0, -1]
        assert score == pytest.approx(float(last[1] - last[2]), abs=1e-4)


@pytest.mark.skipif("MODEL_DIR" not in os.environ, reason="needs local weights")
def test_real_model():
    model = load(Path(os.environ["MODEL_DIR"]))
    scores = model.score(
        Batch(query="container orchestration", names=["TensorFlow", "Kubernetes"])
    )
    assert scores[1] > scores[0]
    if isinstance(model, InstructionReranker):
        names = ["Kafka Streams: client library for Kafka", "Pulsar: message broker"]
        question = "alternative to Kafka (distributed event streaming platform)"
        scores = model.score(Batch(query=question, names=names))
        assert scores[1] > scores[0]

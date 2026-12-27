import os
from pathlib import Path

import numpy as np
import pytest
from pydantic import ValidationError

from app import Batch, CrossEncoder, app, available, rerank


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


@pytest.mark.skipif("MODEL_DIR" not in os.environ, reason="needs local ONNX weights")
def test_real_model():
    model = CrossEncoder(Path(os.environ["MODEL_DIR"]))
    scores = model.score(
        Batch(query="container orchestration", names=["TensorFlow", "Kubernetes"])
    )
    assert scores[1] > scores[0]

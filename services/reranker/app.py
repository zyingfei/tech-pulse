"""CPU-only cross-encoder pair scoring. No model downloads or remote calls at serving time."""

import os
from contextlib import asynccontextmanager
from pathlib import Path
from threading import Lock
from typing import Annotated

import numpy as np
import onnxruntime as ort
from fastapi import FastAPI, HTTPException
from pydantic import BaseModel, Field, StringConstraints
from tokenizers import Tokenizer

Name = Annotated[
    str, StringConstraints(strip_whitespace=True, min_length=1, max_length=256)
]


class Batch(BaseModel):
    query: Annotated[
        str, StringConstraints(strip_whitespace=True, min_length=1, max_length=512)
    ]
    names: list[Name] = Field(min_length=2, max_length=50)


class CrossEncoder:
    def __init__(self, directory: Path):
        self.tokenizer = Tokenizer.from_file(str(directory / "tokenizer.json"))
        self.tokenizer.enable_truncation(max_length=128)
        # DeBERTa and XLM-R exports spell the padding token differently.
        pad = next(
            p for p in ("[PAD]", "<pad>") if self.tokenizer.token_to_id(p) is not None
        )
        self.tokenizer.enable_padding(
            pad_id=self.tokenizer.token_to_id(pad), pad_token=pad
        )
        options = ort.SessionOptions()
        options.intra_op_num_threads = 4
        options.add_session_config_entry("session.intra_op.allow_spinning", "0")
        self.session = ort.InferenceSession(
            str(directory / "model.onnx"), options, providers=["CPUExecutionProvider"]
        )

    def score(self, batch: Batch) -> list[float]:
        # Encode pairs jointly. The model returns one uncalibrated relevance logit per pair.
        pairs = self.tokenizer.encode_batch(
            [(batch.query, name) for name in batch.names]
        )
        inputs = {
            "input_ids": np.asarray([p.ids for p in pairs], dtype=np.int64),
            "attention_mask": np.asarray(
                [p.attention_mask for p in pairs], dtype=np.int64
            ),
        }
        logits = self.session.run(None, inputs)[0].reshape(-1)
        if len(logits) != len(pairs) or not np.isfinite(logits).all():
            raise ValueError("Invalid cross-encoder output")
        return logits.tolist()


@asynccontextmanager
async def lifespan(app: FastAPI):
    app.state.model = CrossEncoder(Path(os.environ["MODEL_DIR"]))
    yield


app = FastAPI(lifespan=lifespan)
available = Lock()


@app.post("/v1/rerank")
def rerank(batch: Batch) -> dict[str, list[float]]:
    # Don't let slow CPU work accumulate once the gateway has fallen back.
    if not available.acquire(blocking=False):
        raise HTTPException(503, "Reranker busy")
    try:
        return {"scores": app.state.model.score(batch)}
    finally:
        available.release()

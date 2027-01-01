"""CPU-only pair scoring for the gateway. No model downloads or remote calls at serving time."""

import os
from contextlib import asynccontextmanager
from pathlib import Path
from threading import Lock
from typing import Annotated

import numpy as np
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
    """An ONNX cross-encoder: reads the question and one text together, returns one logit."""

    def __init__(self, directory: Path):
        import onnxruntime as ort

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


class InstructionReranker:
    """Qwen3-Reranker: a small language model that answers yes or no for each text.

    It follows an instruction, so it can tell a replacement for X from an add-on for X. The prompt
    is the model card's. The part before the text is the same for the whole batch, so it is
    computed once and reused; that is what makes the model fast enough here.
    """

    INSTRUCTION = (
        "Given a software search query, judge whether the Document is a product the user would "
        "want in the results. If the query asks for an alternative to a product, the Document "
        "must be able to replace that product."
    )
    SYSTEM = (
        "Judge whether the Document meets the requirements based on the Query and the Instruct "
        'provided. Note that the answer can only be "yes" or "no".'
    )
    MAX_TEXT_TOKENS = 80
    BATCH = 25

    def __init__(self, directory: Path):
        import torch
        from transformers import AutoModelForCausalLM

        self.torch = torch
        torch.set_num_threads(4)
        self.tokenizer = Tokenizer.from_file(str(directory / "tokenizer.json"))
        # bfloat16 is several times slower than float32 unless the CPU computes it in hardware.
        native = torch.cpu.get_capabilities().get("avx512_bf16", False)
        dtype = os.environ.get("RERANKER_DTYPE") or (
            "bfloat16" if native else "float32"
        )
        lm = AutoModelForCausalLM.from_pretrained(
            directory, dtype=getattr(torch, dtype), local_files_only=True
        ).eval()
        self.model = lm.model
        answers = [self.tokenizer.token_to_id(w) for w in ("yes", "no")]
        self.answers = lm.lm_head.weight[answers].detach().float()
        self.suffix = self._ids(
            "<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n"
        )
        prefix = (
            f"<|im_start|>system\n{self.SYSTEM}<|im_end|>\n<|im_start|>user\n"
            f"<Instruct>: {self.INSTRUCTION}\n<Query>:"
        )
        with torch.inference_mode():
            self.prefix = self._extend(None, self._ids(prefix))

    def _ids(self, text: str) -> list[int]:
        return self.tokenizer.encode(text, add_special_tokens=False).ids

    def _cache(self, state, rows: int = 1):
        from transformers import DynamicCache

        cache = DynamicCache()
        for layer, (keys, values) in enumerate(state or []):
            cache.update(
                keys.expand(rows, -1, -1, -1), values.expand(rows, -1, -1, -1), layer
            )
        return cache

    def _extend(self, state, ids: list[int]):
        out = self.model(
            self.torch.tensor([ids]), past_key_values=self._cache(state), use_cache=True
        )
        return [(layer.keys, layer.values) for layer in out.past_key_values.layers]

    def score(self, batch: Batch) -> list[float]:
        torch = self.torch
        texts = [
            self._ids(f" {name}")[: self.MAX_TEXT_TOKENS] + self.suffix
            for name in batch.names
        ]
        scores = [0.0] * len(texts)
        order = sorted(range(len(texts)), key=lambda i: len(texts[i]))
        with torch.inference_mode():
            shared = self._extend(
                self.prefix, self._ids(f" {batch.query}\n<Document>:")
            )
            start = shared[0][0].shape[2]
            for at in range(0, len(order), self.BATCH):
                rows = order[at : at + self.BATCH]
                lengths = torch.tensor([len(texts[i]) for i in rows])
                width = int(lengths.max())
                ids = torch.zeros((len(rows), width), dtype=torch.long)
                for row, i in enumerate(rows):
                    ids[row, : len(texts[i])] = torch.tensor(texts[i])
                mask = torch.ones((len(rows), start + width), dtype=torch.long)
                mask[:, start:] = torch.arange(width)[None] < lengths[:, None]
                hidden = self.model(
                    ids,
                    past_key_values=self._cache(shared, len(rows)),
                    attention_mask=mask,
                    position_ids=torch.arange(start, start + width).expand(
                        len(rows), -1
                    ),
                    use_cache=True,
                ).last_hidden_state
                last = hidden[torch.arange(len(rows)), lengths - 1].float()
                yes, no = (last @ self.answers.T).unbind(1)
                for i, value in zip(rows, (yes - no).tolist()):
                    scores[i] = value
        if not np.isfinite(scores).all():
            raise ValueError("Invalid reranker output")
        return scores


def load(directory: Path):
    """An ONNX export is a cross-encoder. Otherwise expect Qwen3-Reranker weights."""
    onnx = (directory / "model.onnx").exists()
    return CrossEncoder(directory) if onnx else InstructionReranker(directory)


@asynccontextmanager
async def lifespan(app: FastAPI):
    app.state.model = load(Path(os.environ["MODEL_DIR"]))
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

from pydantic import BaseModel, Field


class SpanRequest(BaseModel):
    text: str = Field(default="", max_length=40_000)
    labels: list[str] = Field(default_factory=list)
    threshold: float = Field(default=0.3, ge=0.0, le=1.0)
    chunk_chars: int = Field(default=1_500, gt=0)
    chunk_overlap: int = Field(default=200, ge=0)
    max_chunks: int = Field(default=40, gt=0)


class SpanHit(BaseModel):
    text: str
    label: str
    score: float
    char_start: int
    char_end: int
    chunk_idx: int


class SpanStats(BaseModel):
    chunks_processed: int
    model_name: str
    phrase_matcher_hits: int
    inference_ms: int
    degraded: bool


class SpanResponse(BaseModel):
    spans: list[SpanHit]
    stats: SpanStats

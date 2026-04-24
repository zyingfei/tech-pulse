from __future__ import annotations

import logging
import time
from dataclasses import dataclass
from typing import Any
from urllib.parse import urlparse

import grpc
import httpx
from google.protobuf import descriptor_pb2, descriptor_pool, message_factory

from .config import Settings
from .schemas import SpanHit, SpanRequest, SpanResponse, SpanStats

try:
    from gliner import GLiNER
except Exception:  # pragma: no cover - import depends on optional native deps
    GLiNER = None

try:
    import spacy
    from spacy.matcher import PhraseMatcher
except Exception:  # pragma: no cover - import depends on optional native deps
    spacy = None
    PhraseMatcher = None

log = logging.getLogger(__name__)

CATALOG_ALIAS_LABEL = "catalog_alias_match"


@dataclass(frozen=True)
class TextChunk:
    index: int
    start: int
    end: int
    text: str


@dataclass(frozen=True)
class PhraseHit:
    text: str
    char_start: int
    char_end: int


def chunk_text(
    text: str,
    chunk_chars: int = 1_500,
    chunk_overlap: int = 200,
    max_chunks: int = 40,
) -> list[TextChunk]:
    if not text:
        return []
    if chunk_chars <= 0:
        raise ValueError("chunk_chars must be positive")
    if max_chunks <= 0:
        return []
    step = max(1, chunk_chars - max(0, chunk_overlap))
    chunks: list[TextChunk] = []
    start = 0
    while start < len(text) and len(chunks) < max_chunks:
        end = min(len(text), start + chunk_chars)
        chunks.append(TextChunk(len(chunks), start, end, text[start:end]))
        if end >= len(text):
            break
        start += step
    return chunks


class CatalogAliasLoader:
    def __init__(self, catalog_url: str, timeout_ms: int) -> None:
        self._catalog_url = catalog_url.strip()
        self._timeout = max(timeout_ms / 1000.0, 0.1)

    def load_aliases(self) -> list[str]:
        if not self._catalog_url:
            return []
        if self._catalog_url.startswith(("http://", "https://")):
            return self._load_http()
        return self._load_grpc()

    def _load_http(self) -> list[str]:
        response = httpx.get(self._catalog_url, timeout=self._timeout)
        response.raise_for_status()
        payload = response.json()
        aliases = payload.get("aliases", payload) if isinstance(payload, dict) else payload
        return _normalize_aliases(aliases)

    def _load_grpc(self) -> list[str]:
        request_cls, response_cls = _catalog_message_classes()
        target = _grpc_target(self._catalog_url)
        stub = grpc.insecure_channel(target).unary_unary(
            "/techpulse.catalog.CatalogService/GetAliasEnrichment",
            request_serializer=lambda message: message.SerializeToString(),
            response_deserializer=response_cls.FromString,
        )
        response = stub(request_cls(), timeout=self._timeout)
        aliases = [
            {"alias_text": alias.alias_text}
            for alias in getattr(response, "aliases", [])
            if getattr(alias, "alias_text", "").strip()
        ]
        return _normalize_aliases(aliases)


class AliasPhraseMatcher:
    def __init__(self, aliases: list[str]) -> None:
        self._aliases = [alias for alias in aliases if alias.strip()]
        self._nlp = None
        self._matcher = None
        if self._aliases and spacy is not None and PhraseMatcher is not None:
            self._nlp = spacy.blank("en")
            self._matcher = PhraseMatcher(self._nlp.vocab, attr="LOWER")
            patterns = [self._nlp.make_doc(alias) for alias in self._aliases]
            self._matcher.add("CATALOG_ALIAS", patterns)

    @property
    def enabled(self) -> bool:
        return self._matcher is not None and self._nlp is not None

    def find(self, text: str) -> list[PhraseHit]:
        if not self.enabled or not text:
            return []
        doc = self._nlp(text)
        hits: list[PhraseHit] = []
        for _, start, end in self._matcher(doc):
            span = doc[start:end]
            hits.append(PhraseHit(span.text, span.start_char, span.end_char))
        return hits


class GlinerPredictor:
    def __init__(self, settings: Settings) -> None:
        self._settings = settings
        self._model = None

    def predict(self, text: str, labels: list[str], threshold: float) -> list[dict[str, Any]]:
        if not text or not labels or GLiNER is None:
            return []
        model = self._load_model()
        if model is None:
            return []
        raw = model.predict_entities(text, labels, threshold=threshold)
        hits: list[dict[str, Any]] = []
        for item in raw or []:
            char_start = _coerce_index(item, "start", "start_idx", "char_start")
            char_end = _coerce_index(item, "end", "end_idx", "char_end")
            if char_start is None or char_end is None or char_end <= char_start:
                continue
            hit_text = str(item.get("text") or text[char_start:char_end]).strip()
            if not hit_text:
                continue
            hits.append(
                {
                    "text": hit_text,
                    "label": str(item.get("label", "")),
                    "score": float(item.get("score", 0.0)),
                    "char_start": char_start,
                    "char_end": char_end,
                }
            )
        return hits

    def _load_model(self) -> Any:
        if self._model is not None:
            return self._model
        try:
            self._model = GLiNER.from_pretrained(
                self._settings.model_name,
                cache_dir=self._settings.model_cache_dir,
            )
        except Exception as exc:  # pragma: no cover - depends on runtime model download
            log.warning("gliner model load failed: %s", exc)
            self._model = None
        return self._model


class SpanPipeline:
    def __init__(
        self,
        settings: Settings,
        gliner_predictor: GlinerPredictor | None = None,
        alias_matcher: AliasPhraseMatcher | None = None,
        alias_loader: CatalogAliasLoader | None = None,
        now: Any | None = None,
    ) -> None:
        self._settings = settings
        self._gliner_predictor = gliner_predictor or GlinerPredictor(settings)
        self._alias_matcher = alias_matcher or AliasPhraseMatcher([])
        self._alias_loader = alias_loader
        if alias_loader is None and settings.catalog_url:
            self._alias_loader = CatalogAliasLoader(settings.catalog_url, settings.request_timeout_ms)
        self._now = now or time.perf_counter

    def can_refresh_aliases(self) -> bool:
        return self._alias_loader is not None

    def refresh_aliases(self) -> int:
        if self._alias_loader is None:
            return 0
        try:
            aliases = self._alias_loader.load_aliases()
            self._alias_matcher = AliasPhraseMatcher(aliases)
            log.info("catalog alias matcher refreshed with %s aliases", len(aliases))
            return len(aliases)
        except Exception as exc:
            log.warning("catalog alias refresh failed: %s", exc)
            return 0

    def extract(self, request: SpanRequest) -> SpanResponse:
        if not self._settings.enabled:
            return degraded_response(self._settings.model_name)

        chunks = chunk_text(
            request.text,
            chunk_chars=request.chunk_chars,
            chunk_overlap=request.chunk_overlap,
            max_chunks=request.max_chunks,
        )
        started = self._now()
        merged: dict[tuple[int, int, str], SpanHit] = {}
        phrase_hits = 0

        for chunk in chunks:
            for hit in self._gliner_predictor.predict(chunk.text, request.labels, request.threshold):
                span = _to_global_span(
                    hit["text"],
                    hit["label"],
                    hit["score"],
                    hit["char_start"],
                    hit["char_end"],
                    chunk,
                )
                if span is not None:
                    _merge_span(merged, span)

            for hit in self._alias_matcher.find(chunk.text):
                phrase_hits += 1
                span = _to_global_span(
                    hit.text,
                    CATALOG_ALIAS_LABEL,
                    1.0,
                    hit.char_start,
                    hit.char_end,
                    chunk,
                )
                if span is not None:
                    _merge_span(merged, span)

        inference_ms = int((self._now() - started) * 1000)
        spans = sorted(
            merged.values(),
            key=lambda span: (span.char_start, span.char_end, span.text.lower()),
        )
        return SpanResponse(
            spans=spans,
            stats=SpanStats(
                chunks_processed=len(chunks),
                model_name=self._settings.model_name,
                phrase_matcher_hits=phrase_hits,
                inference_ms=inference_ms,
                degraded=False,
            ),
        )


def degraded_response(model_name: str) -> SpanResponse:
    return SpanResponse(
        spans=[],
        stats=SpanStats(
            chunks_processed=0,
            model_name=model_name,
            phrase_matcher_hits=0,
            inference_ms=0,
            degraded=True,
        ),
    )


def _to_global_span(
    text: str,
    label: str,
    score: float,
    local_start: int,
    local_end: int,
    chunk: TextChunk,
) -> SpanHit | None:
    trimmed = text.strip()
    if not trimmed or len(trimmed) < 2 or len(trimmed) > 60:
        return None
    char_start = chunk.start + local_start
    char_end = chunk.start + local_end
    if char_end <= char_start:
        return None
    return SpanHit(
        text=trimmed,
        label=label or "",
        score=float(score),
        char_start=char_start,
        char_end=char_end,
        chunk_idx=chunk.index,
    )


def _merge_span(merged: dict[tuple[int, int, str], SpanHit], candidate: SpanHit) -> None:
    key = (candidate.char_start, candidate.char_end, candidate.text)
    existing = merged.get(key)
    if existing is None:
        merged[key] = candidate
        return
    if candidate.score > existing.score or (
        candidate.score == existing.score
        and existing.label == CATALOG_ALIAS_LABEL
        and candidate.label != CATALOG_ALIAS_LABEL
    ):
        merged[key] = candidate


def _normalize_aliases(raw_aliases: Any) -> list[str]:
    normalized: list[str] = []
    seen: set[str] = set()
    for alias in raw_aliases or []:
        value = alias
        if isinstance(alias, dict):
            value = alias.get("alias_text") or alias.get("aliasText")
        if value is None:
            continue
        text = str(value).strip()
        key = text.casefold()
        if not text or key in seen:
            continue
        seen.add(key)
        normalized.append(text)
    return normalized


def _coerce_index(payload: dict[str, Any], *keys: str) -> int | None:
    for key in keys:
        value = payload.get(key)
        if isinstance(value, int):
            return value
        if isinstance(value, float):
            return int(value)
    return None


def _grpc_target(raw_target: str) -> str:
    if "://" not in raw_target:
        return raw_target
    parsed = urlparse(raw_target)
    if parsed.scheme in {"grpc", "dns", "static"}:
        return f"{parsed.netloc}{parsed.path}".strip("/")
    return raw_target


def _catalog_message_classes() -> tuple[type[Any], type[Any]]:
    pool = descriptor_pool.DescriptorPool()

    common_file = descriptor_pb2.FileDescriptorProto()
    common_file.name = "techpulse/common.proto"
    common_file.package = "techpulse.common"
    common_file.syntax = "proto3"
    common_file.message_type.add().name = "RequestContext"
    pool.Add(common_file)

    catalog_file = descriptor_pb2.FileDescriptorProto()
    catalog_file.name = "techpulse/catalog.proto"
    catalog_file.package = "techpulse.catalog"
    catalog_file.syntax = "proto3"
    catalog_file.dependency.append("techpulse/common.proto")

    request = catalog_file.message_type.add()
    request.name = "GetAliasEnrichmentRequest"
    context_field = request.field.add()
    context_field.name = "context"
    context_field.number = 10
    context_field.label = descriptor_pb2.FieldDescriptorProto.LABEL_OPTIONAL
    context_field.type = descriptor_pb2.FieldDescriptorProto.TYPE_MESSAGE
    context_field.type_name = ".techpulse.common.RequestContext"

    alias = catalog_file.message_type.add()
    alias.name = "AliasEnrichment"
    for field_number, (name, field_type) in enumerate(
        [
            ("entity_id", descriptor_pb2.FieldDescriptorProto.TYPE_STRING),
            ("alias_text", descriptor_pb2.FieldDescriptorProto.TYPE_STRING),
            ("match_policy", descriptor_pb2.FieldDescriptorProto.TYPE_STRING),
            ("alias_kind", descriptor_pb2.FieldDescriptorProto.TYPE_STRING),
            ("surfaceable", descriptor_pb2.FieldDescriptorProto.TYPE_BOOL),
            ("ambiguity_score", descriptor_pb2.FieldDescriptorProto.TYPE_FLOAT),
        ],
        start=1,
    ):
        field = alias.field.add()
        field.name = name
        field.number = field_number
        field.label = descriptor_pb2.FieldDescriptorProto.LABEL_OPTIONAL
        field.type = field_type

    response = catalog_file.message_type.add()
    response.name = "GetAliasEnrichmentResponse"
    aliases_field = response.field.add()
    aliases_field.name = "aliases"
    aliases_field.number = 1
    aliases_field.label = descriptor_pb2.FieldDescriptorProto.LABEL_REPEATED
    aliases_field.type = descriptor_pb2.FieldDescriptorProto.TYPE_MESSAGE
    aliases_field.type_name = ".techpulse.catalog.AliasEnrichment"
    pool.Add(catalog_file)

    request_cls = message_factory.GetMessageClass(
        pool.FindMessageTypeByName("techpulse.catalog.GetAliasEnrichmentRequest")
    )
    response_cls = message_factory.GetMessageClass(
        pool.FindMessageTypeByName("techpulse.catalog.GetAliasEnrichmentResponse")
    )
    return request_cls, response_cls

from __future__ import annotations

import time

from fastapi.testclient import TestClient

from ner_sidecar.config import Settings
from ner_sidecar.main import create_app
from ner_sidecar.schemas import SpanRequest
from ner_sidecar.spans import AliasPhraseMatcher, SpanPipeline, chunk_text


class FakePredictor:
    def __init__(self, finder):
        self._finder = finder

    def predict(self, text, labels, threshold):
        return self._finder(text, labels, threshold)


def test_chunk_text_produces_expected_overlap_windows():
    text = "".join(str(index % 10) for index in range(5_000))

    chunks = chunk_text(text, chunk_chars=1_500, chunk_overlap=200, max_chunks=40)

    assert len(chunks) == 4
    assert [(chunk.start, chunk.end) for chunk in chunks] == [
        (0, 1_500),
        (1_300, 2_800),
        (2_600, 4_100),
        (3_900, 5_000),
    ]
    assert text[chunks[0].end - 200 : chunks[0].end] == text[chunks[1].start : chunks[1].start + 200]


def test_dedupes_same_span_seen_in_overlapping_chunks():
    text = "a" * 85 + "Kubernetes" + "b" * 120
    pipeline = SpanPipeline(
        Settings(enabled=True, catalog_url=None),
        gliner_predictor=FakePredictor(
            lambda chunk, labels, threshold: (
                [
                    {
                        "text": "Kubernetes",
                        "label": "container technology",
                        "score": 0.7,
                        "char_start": chunk.index("Kubernetes"),
                        "char_end": chunk.index("Kubernetes") + len("Kubernetes"),
                    }
                ]
                if "Kubernetes" in chunk
                else []
            )
        ),
        alias_matcher=AliasPhraseMatcher([]),
    )

    response = pipeline.extract(
        SpanRequest(
            text=text,
            labels=["container technology"],
            chunk_chars=100,
            chunk_overlap=20,
            max_chunks=10,
        )
    )

    assert len(response.spans) == 1
    assert response.spans[0].text == "Kubernetes"
    assert response.spans[0].char_start == 85


def test_gliner_only_path_works_without_catalog_matcher():
    pipeline = SpanPipeline(
        Settings(enabled=True, catalog_url=None),
        gliner_predictor=FakePredictor(
            lambda chunk, labels, threshold: [
                {
                    "text": "Kubernetes",
                    "label": "container technology",
                    "score": 0.91,
                    "char_start": 0,
                    "char_end": 10,
                }
            ]
        ),
        alias_matcher=AliasPhraseMatcher([]),
    )

    response = pipeline.extract(
        SpanRequest(text="Kubernetes", labels=["container technology"])
    )

    assert [span.text for span in response.spans] == ["Kubernetes"]
    assert response.stats.degraded is False


def test_spans_endpoint_returns_known_span_with_fake_pipeline():
    pipeline = SpanPipeline(
        Settings(enabled=True, catalog_url=None),
        gliner_predictor=FakePredictor(
            lambda chunk, labels, threshold: [
                {
                    "text": "Kubernetes",
                    "label": "container technology",
                    "score": 0.88,
                    "char_start": chunk.index("Kubernetes"),
                    "char_end": chunk.index("Kubernetes") + len("Kubernetes"),
                }
            ]
            if "Kubernetes" in chunk
            else []
        ),
        alias_matcher=AliasPhraseMatcher([]),
    )
    client = TestClient(create_app(Settings(enabled=True, catalog_url=None), pipeline))

    response = client.post(
        "/v1/spans",
        json={
            "text": "Kubernetes makes container orchestration easier.",
            "labels": ["container technology"],
        },
    )

    assert response.status_code == 200
    body = response.json()
    assert body["spans"][0]["text"] == "Kubernetes"
    assert body["spans"][0]["score"] > 0


def test_request_timeout_returns_degraded_response():
    pipeline = SpanPipeline(
        Settings(enabled=True, catalog_url=None, request_timeout_ms=10),
        gliner_predictor=FakePredictor(
            lambda chunk, labels, threshold: (
                time.sleep(0.05)
                or [
                    {
                        "text": "Kubernetes",
                        "label": "container technology",
                        "score": 0.5,
                        "char_start": 0,
                        "char_end": 10,
                    }
                ]
            )
        ),
        alias_matcher=AliasPhraseMatcher([]),
    )
    client = TestClient(create_app(Settings(enabled=True, catalog_url=None, request_timeout_ms=10), pipeline))

    response = client.post(
        "/v1/spans",
        json={"text": "Kubernetes", "labels": ["container technology"]},
    )

    assert response.status_code == 200
    assert response.json()["stats"]["degraded"] is True

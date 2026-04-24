from __future__ import annotations

import asyncio
import contextlib
import logging
from collections.abc import AsyncIterator

from fastapi import FastAPI, HTTPException, Request

from .config import Settings, get_settings
from .schemas import SpanRequest, SpanResponse
from .spans import SpanPipeline, degraded_response

log = logging.getLogger(__name__)


def create_app(
    settings: Settings | None = None,
    pipeline: SpanPipeline | None = None,
) -> FastAPI:
    app_settings = settings or get_settings()
    app_pipeline = pipeline or SpanPipeline(app_settings)

    @contextlib.asynccontextmanager
    async def lifespan(_: FastAPI) -> AsyncIterator[None]:
        refresh_task: asyncio.Task[None] | None = None
        if app_pipeline.can_refresh_aliases():
            await asyncio.to_thread(app_pipeline.refresh_aliases)
            refresh_task = asyncio.create_task(_refresh_aliases(app_pipeline))
        try:
            yield
        finally:
            if refresh_task is not None:
                refresh_task.cancel()
                with contextlib.suppress(asyncio.CancelledError):
                    await refresh_task

    app = FastAPI(title="TechPulse NER Sidecar", lifespan=lifespan)
    app.state.settings = app_settings
    app.state.pipeline = app_pipeline

    @app.get("/health")
    async def health() -> dict[str, str]:
        return {"status": "ok"}

    @app.post("/v1/spans", response_model=SpanResponse)
    async def spans(body: SpanRequest, request: Request) -> SpanResponse:
        settings_obj: Settings = request.app.state.settings
        pipeline_obj: SpanPipeline = request.app.state.pipeline
        if len(body.text) > settings_obj.max_input_chars:
            raise HTTPException(
                status_code=413,
                detail=f"text exceeds max of {settings_obj.max_input_chars} chars",
            )
        if not settings_obj.enabled:
            return degraded_response(settings_obj.model_name)
        try:
            return await asyncio.wait_for(
                asyncio.to_thread(pipeline_obj.extract, body),
                timeout=settings_obj.request_timeout_ms / 1000.0,
            )
        except TimeoutError:
            log.warning("span request timed out after %sms", settings_obj.request_timeout_ms)
            return degraded_response(settings_obj.model_name)
        except Exception as exc:
            log.warning("span request failed: %s", exc)
            return degraded_response(settings_obj.model_name)

    return app


async def _refresh_aliases(pipeline: SpanPipeline) -> None:
    while True:
        await asyncio.sleep(3600)
        await asyncio.to_thread(pipeline.refresh_aliases)


app = create_app()

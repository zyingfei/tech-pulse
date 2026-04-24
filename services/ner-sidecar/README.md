# NER Sidecar

Python sidecar for shadow-mode span generation with GLiNER zero-shot NER plus spaCy phrase matching.

## Run

```bash
pip install -e ".[dev]"
uvicorn ner_sidecar.main:app --host 0.0.0.0 --port 8080
```

## Endpoints

- `GET /health`
- `POST /v1/spans`

## Configuration

- `NER_SIDECAR_MODEL_NAME`
- `NER_SIDECAR_ENABLED`
- `NER_SIDECAR_CATALOG_URL`
- `NER_SIDECAR_MAX_INPUT_CHARS`
- `NER_SIDECAR_REQUEST_TIMEOUT_MS`

GLiNER model weights are loaded on first startup and cached under `/data/.cache/gliner`.

## Test

```bash
pytest
```

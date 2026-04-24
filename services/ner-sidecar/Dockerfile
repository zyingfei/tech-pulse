FROM python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    NER_SIDECAR_MODEL_CACHE_DIR=/data/.cache/gliner

WORKDIR /app

COPY pyproject.toml README.md ./
COPY src ./src

RUN pip install --no-cache-dir .

EXPOSE 8080

CMD ["uvicorn", "ner_sidecar.main:app", "--host", "0.0.0.0", "--port", "8080"]

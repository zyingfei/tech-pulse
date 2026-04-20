# Pipeline image: runs the batch ETL inside K3s.
FROM python:3.11-slim

# Install uv for fast dependency resolution
COPY --from=ghcr.io/astral-sh/uv:latest /uv /usr/local/bin/uv

WORKDIR /app

# Install deps first (cache-friendly layer)
COPY pipeline/pyproject.toml pipeline/pyproject.toml
RUN cd pipeline && uv sync --no-dev

# Copy pipeline source + data schema (needed by load_postgres)
COPY pipeline/ pipeline/
COPY services/entity-catalog/src/main/resources/db/migration/ \
     services/entity-catalog/src/main/resources/db/migration/

# Data directory — mount a PVC here for persistence
RUN mkdir -p data

ENTRYPOINT ["uv", "run", "--project", "pipeline", "python", "pipeline/src/prefect_pipeline.py"]

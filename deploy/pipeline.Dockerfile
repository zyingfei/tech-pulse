# Pipeline image: runs the batch ETL inside K3s.
FROM python:3.11-slim

# Install uv for fast dependency resolution (pip install avoids
# cross-image COPY which breaks k3s ctr images import)
RUN pip install --no-cache-dir uv

WORKDIR /app

# Install deps first (cache-friendly layer).
# Include the ml + embeddings optional groups so Stage 6 (train) has
# lightgbm / sentence-transformers / onnxruntime available; otherwise the
# trainer fails with ModuleNotFoundError on first invocation.
COPY pipeline/pyproject.toml pipeline/pyproject.toml
RUN cd pipeline && uv sync --no-dev --extra ml --extra embeddings

# Copy pipeline source + data schema (needed by load_postgres)
COPY pipeline/ pipeline/
COPY services/entity-catalog/src/main/resources/db/migration/ \
     services/entity-catalog/src/main/resources/db/migration/

# Data directory — mount a PVC here for persistence
RUN mkdir -p data

ENTRYPOINT ["uv", "run", "--project", "pipeline", "python", "pipeline/src/prefect_pipeline.py"]

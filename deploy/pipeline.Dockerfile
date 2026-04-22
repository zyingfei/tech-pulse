# Pipeline image: runs the batch ETL inside K3s.
FROM python:3.11-slim

# System libraries needed by ML dependencies at runtime:
# - libgomp1  — OpenMP runtime, required by lightgbm (Stage 6 trainer)
# The python:3.11-slim base omits these to stay small; without them the
# trainer fails at import time with:
#   OSError: libgomp.so.1: cannot open shared object file
RUN apt-get update \
    && apt-get install -y --no-install-recommends libgomp1 \
    && rm -rf /var/lib/apt/lists/*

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

# Curated seed YAMLs used at load time (curated_aliases.yaml is the floor
# of dogfood-query acronym coverage) and at ingest time (curated entities,
# entity_stop_phrases).
#
# CRITICAL: seeds go OUTSIDE /app/data/ because admin-service's
# KubernetesJobBackend mounts a PVC at /app/data for parquet persistence
# across runs. A PVC mount overlays the image's baked files — putting
# seeds under /app/data/seeds/ means they vanish at pod startup even
# though the image build has them.
#
# Ship the canonical copy at /app/seeds/ (outside the PVC mount) AND a
# shadow copy at /app/data/seeds/ (overwritten by the mount at runtime,
# kept only so tests that run outside the container against the image's
# / still see something at the legacy path). Python code resolves via
# env var TECHPULSE_SEEDS_DIR (defaults to /app/seeds when the legacy
# path is a mount, or the legacy path otherwise for backwards-compat).
COPY data/seeds/ /app/seeds/
COPY data/seeds/ data/seeds/

RUN test -f /app/seeds/curated_aliases.yaml \
    && test -f /app/seeds/entity_stop_phrases.yaml \
    || (echo "ERROR: /app/seeds/ YAMLs missing — check .dockerignore" && ls -la /app/seeds/ && exit 1)

# Data directory — mount a PVC here for persistence (non-seed data)
RUN mkdir -p data/edges data/training data/features data/coverage

# Expose canonical seeds path via env var — Python code picks this up
# first, falling back to repo-root-relative data/seeds/ for local dev.
ENV TECHPULSE_SEEDS_DIR=/app/seeds

ENTRYPOINT ["uv", "run", "--project", "pipeline", "python", "pipeline/src/prefect_pipeline.py"]

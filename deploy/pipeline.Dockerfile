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
# entity_stop_phrases). Bundled into the image so load_postgres +
# resolve_entities + cleanup_phantom_entities can all read them without a
# separate config mount.
COPY data/seeds/ data/seeds/

# Fail the build loudly if the seeds didn't actually copy — previous
# iterations of this PR hit a subtle .dockerignore negation issue where
# the image quietly shipped without these files. Every deploy with
# an empty seeds dir must fail at BUILD time, not at runtime halfway
# through a 30-min pipeline.
RUN test -f data/seeds/curated_aliases.yaml \
    && test -f data/seeds/entity_stop_phrases.yaml \
    || (echo "ERROR: data/seeds/ YAMLs missing from build context — check .dockerignore" && ls -la data/seeds/ && exit 1)

# Data directory — mount a PVC here for persistence (non-seed data)
RUN mkdir -p data/edges data/training data/features data/coverage

ENTRYPOINT ["uv", "run", "--project", "pipeline", "python", "pipeline/src/prefect_pipeline.py"]

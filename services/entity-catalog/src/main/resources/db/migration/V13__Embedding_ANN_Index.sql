-- IVFFlat index on technology_embedding for approximate nearest neighbor search.
--
-- The technology_embedding table (V1) stores vector(384) embeddings from
-- sentence-transformers (all-MiniLM-L6-v2). This migration adds an IVFFlat
-- index for cosine distance (<=> operator) to enable efficient ANN retrieval.
--
-- lists=100 is appropriate for up to ~50K entities (sqrt(N) heuristic).
-- probes should be set at query time via SET ivfflat.probes = 10.

CREATE INDEX IF NOT EXISTS idx_tech_embedding_ivfflat
    ON technology_embedding
    USING ivfflat (embedding vector_cosine_ops)
    WITH (lists = 100);

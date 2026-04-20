-- Admin Service Control Plane Schema

CREATE TABLE IF NOT EXISTS source_run (
    source_run_id TEXT PRIMARY KEY,
    source TEXT NOT NULL,
    ingestion_version TEXT NOT NULL,
    notes TEXT,
    status TEXT NOT NULL,
    started_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    completed_at TIMESTAMP WITH TIME ZONE
);

CREATE TABLE IF NOT EXISTS artifact (
    artifact_id TEXT PRIMARY KEY,
    source_run_id TEXT NOT NULL REFERENCES source_run(source_run_id),
    layer TEXT NOT NULL,
    source TEXT NOT NULL,
    source_uri TEXT,
    uri TEXT NOT NULL,
    format TEXT NOT NULL,
    row_count BIGINT,
    checksum TEXT,
    ingestion_version TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS entity_snapshot (
    version TEXT PRIMARY KEY,
    snapshot_url TEXT,
    entity_count INTEGER,
    source_run_id TEXT REFERENCES source_run(source_run_id),
    status TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP
);

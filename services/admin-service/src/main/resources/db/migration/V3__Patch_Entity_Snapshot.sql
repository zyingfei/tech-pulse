-- Patch entity_snapshot for installations that had the table created before V1
-- was made idempotent (IF NOT EXISTS).  Those tables lack status and source_run_id.

ALTER TABLE entity_snapshot
    ADD COLUMN IF NOT EXISTS status        TEXT NOT NULL DEFAULT 'UNKNOWN',
    ADD COLUMN IF NOT EXISTS source_run_id TEXT REFERENCES source_run(source_run_id);

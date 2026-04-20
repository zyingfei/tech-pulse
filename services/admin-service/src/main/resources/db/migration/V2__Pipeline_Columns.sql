-- Extend source_run for pipeline control plane.
-- Pipeline runs use source = 'pipeline' and populate these new columns.

ALTER TABLE source_run
    ADD COLUMN IF NOT EXISTS run_spec   JSONB,
    ADD COLUMN IF NOT EXISTS spec_hash  TEXT,
    ADD COLUMN IF NOT EXISTS preset     TEXT,
    ADD COLUMN IF NOT EXISTS job_name   TEXT;

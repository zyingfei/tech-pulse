-- Extend source_run for pipeline control plane.
-- Pipeline runs use source = 'pipeline' and populate these new columns.

ALTER TABLE source_run
    ADD COLUMN run_spec   JSONB,
    ADD COLUMN spec_hash  TEXT,
    ADD COLUMN preset     TEXT,
    ADD COLUMN job_name   TEXT;

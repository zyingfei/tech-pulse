-- V20: Seed initial browser_sidepanel / browser_ranker LinearScorer row in the
-- active slot (design §5.1). Reuses the existing LinearScorer artifact.
-- If no legacy active linear discover row exists yet, the subquery yields NULL
-- and feature_schema_hash remains NULL until a real browser model is registered.

INSERT INTO model_registry_entry (model_id, version, artifact_url, status,
                                  surface_scope, model_family, slot, runtime,
                                  feature_schema_hash)
VALUES ('baseline-linear-browser-v1', '1', 'linear:baseline', 'active',
        'browser_sidepanel', 'browser_ranker', 'active', 'linear',
        (SELECT feature_schema_hash FROM model_registry_entry
          WHERE status = 'active' AND runtime = 'linear' AND slot = 'active'
            AND surface_scope IS NULL
          LIMIT 1))
ON CONFLICT DO NOTHING;

INSERT INTO shadow_sampling_policy (surface_scope, model_family,
                                    enabled, sample_rate, max_extra_latency_ms)
VALUES ('browser_sidepanel', 'browser_ranker', FALSE, 0.0, 200)
ON CONFLICT (surface_scope, model_family) DO NOTHING;

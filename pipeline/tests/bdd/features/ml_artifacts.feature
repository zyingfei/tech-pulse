@live
Feature: ML artifacts exist after homelab_full pipeline run
  Stage 6 (train) is now part of the homelab_full preset. After a successful
  run admin-service should have populated the model registry and the
  embeddings table — assert enough to know Track A + Track B actually ran.

  Scenario: Engagement ranker row in model_registry_entry
    When I count rows in model_registry_entry for model_id "engagement-lgbm-v1"
    Then at least 1 row exists

  Scenario: Technology embeddings are populated
    When I count non-null vector rows in technology_embedding
    Then at least 100 rows exist

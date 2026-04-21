@live
Feature: ML artifacts exist after opt-in training run
  Stage 6 (train) is opt-in for homelab_full — CI sets run_training=true (or a
  caller adds "train" to pipeline_stages) which admin-service translates into
  PIPELINE_TRAIN=1 on the pipeline pod. After a successful run with training
  enabled, the model registry and the embeddings table should be populated —
  assert enough to know Track A + Track B actually ran. Both scenarios skip
  gracefully on environments that haven't migrated the tables yet.

  Scenario: Engagement ranker row in model_registry_entry
    When I count rows in model_registry_entry for model_id "engagement-lgbm-v1"
    Then at least 1 row exists

  Scenario: Technology embeddings are populated
    When I count non-null vector rows in technology_embedding
    Then at least 100 rows exist

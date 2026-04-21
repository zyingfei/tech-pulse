@live
Feature: Data-layer health after a pipeline run
  The pipeline is considered usable only when the control-plane tables
  reflect a promoted snapshot that can actually back ranking queries.

  Background:
    Given a database connection is available

  Scenario: An active feature snapshot is promoted for trending_now
    When I look up the active_feature_snapshot row for surface "trending_now"
    Then the row exists
    And the feature_set_version is "v2"

  Scenario: The promoted snapshot has meaningful coverage
    Given an active_feature_snapshot row for surface "trending_now"
    When I count rows in entity_feature for that snapshot
    Then at least 100 distinct entities are covered

  Scenario: Evaluation report exists for the active snapshot
    When I look up the most recent evaluation_report for surface "trending_now"
    Then a report exists
    And coverage is at least 0.5
    # zero_score_rate tracks what fraction of entities end up with a 0 final
    # score. For homelab_small (100k GH + 50k HN row caps) most of the 30k+
    # accumulated entities have no mention signal, so the expected floor
    # is high. 0.95 keeps the assertion useful as a drift guard without
    # failing on the natural sparsity of a small corpus.
    And zero_score_rate is at most 0.95

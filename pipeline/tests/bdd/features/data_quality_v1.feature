@live @data-quality-v1
Feature: Data quality v1 contracts
  Structural / contractual assertions for the multi-stream data-quality-v1
  merge. Scenarios that depend on not-yet-merged schema columns (e.g.
  technology.suppressed_at, tech_adjacency.source, technology_alias.source)
  SKIP instead of fail when the column is absent, so Stream D can land first.

  Background:
    Given the GraphQL endpoint is reachable
    And a database connection is available

  Scenario: trending_now returns only entities with real trend signal
    When I call discoverTechnologies with surface "trending_now" and limit 10 and no seed
    Then every returned entity has a trend_summary row in the database
    And every returned entity has sum of breakout_score growth_score momentum_score greater than zero
    And no returned item has reason_code "quality_fallback"

  Scenario: discover surface may fall back to quality but marks it explicitly
    When I call discoverTechnologies with surface "discover" and limit 20 and no seed
    Then every item with reason_code "quality_fallback" has a non-null quality_score
    And every item without reason_code "quality_fallback" has sum of breakout_score growth_score momentum_score greater than zero

  Scenario: seeded discover surfaces graph-neighbor provenance
    When I call discoverTechnologies with surface "discover" and seed "docker" and limit 10
    Then at least 1 returned item has reason_code "graph_neighbor"

  Scenario: AWS search resolves to Amazon Web Services via alias
    When I call searchTechnologies with query "aws" and limit 5
    Then the top result canonicalName is "Amazon Web Services" or is reached via technology_alias

  Scenario: No phantom stop-phrase entities leak into the graph
    Then no technology.canonical_name matches any phrase in data/seeds/entity_stop_phrases.yaml

  Scenario: dependency_of inverse edges exist
    Then tech_adjacency has at least 1 row with relation_type "dependency_of"

  Scenario: semantically_related edges are structurally valid
    Then every tech_adjacency row with relation_type "semantically_related" has weight between 0.55 and 1.0
    And no tech_adjacency row with relation_type "semantically_related" has from_tech_id equal to to_tech_id

  Scenario: Wikidata P1449 nickname aliases flowed through
    Then technology_alias has at least 1 row with source "wikidata" and alias_type "nickname"

  Scenario: HN live data is within Algolia 30-day window
    When I query the newest trend_metric row with metric_type "hn_mentions"
    Then its timestamp is within 35 days of now

  Scenario: Shadow request does not error even under fallback
    When I call discoverTechnologies with includeShadow true and limit 5 and no seed
    Then the GraphQL response has no top-level errors
    And shadowItems is a non-empty list or shadowMetadata indicates scorer_fallback

  Scenario: Eval harness runs end-to-end against example queries
    When I run run_eval_queries.py on the example queries with limit 5
    Then the combined.csv exists with at least 3 distinct queries represented
    And every row has non-empty scorer, score, and canonicalName

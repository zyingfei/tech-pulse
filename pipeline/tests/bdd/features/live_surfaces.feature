@live
Feature: User-facing recommendation surfaces
  Validates that GraphQL queries used by the frontend return sensibly
  shaped, ranked results against a freshly-imported corpus.

  Background:
    Given the GraphQL endpoint is reachable

  Scenario: Trending Now returns a ranked list
    When I query trendingNow with limit 10
    Then at least 5 items are returned
    And ranks are a 1-based dense sequence
    And every item has a technology name
    And every item has a non-null momentum score
    And the payload carries a schemaVersion

  Scenario: Discover Technologies returns seeded results
    When I query discoverTechnologies with query "python"
    Then at least 1 item is returned
    And every returned item has a non-null score

  Scenario: Search returns well-known entities
    When I query searchTechnologies with query "kubernetes"
    Then at least 1 item is returned
    And the item with canonicalName "Kubernetes" is present
    And that item lists "k8s" as an alias

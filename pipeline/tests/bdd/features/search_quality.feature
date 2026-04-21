@live
Feature: Search quality safeguards
  After PR #55 lands — cleaned-up tech table, short-name merge guard,
  curated essentials seed — the catalog should surface popular entities
  cleanly for the queries users actually type.

  Background:
    Given the GraphQL endpoint is reachable

  Scenario: Search for react returns no duplicate canonical names in top 20
    When I query searchTechnologies with query "react"
    Then no two items in the top 20 share the same canonicalName

  Scenario: Short-name acronyms do not produce false-merge aliases
    When I query searchTechnologies with query "rx"
    Then no returned item lists both "GNU RX" and "ReactiveX" as aliases

  Scenario: Open Container Initiative is reachable from the curated seed
    When I query searchTechnologies with query "oci"
    Then an item with canonicalName "Open Container Initiative" appears in the top 5

  Scenario: WebAssembly is reachable from the curated seed
    When I query searchTechnologies with query "wasm"
    Then an item with canonicalName "WebAssembly" appears in the top 5

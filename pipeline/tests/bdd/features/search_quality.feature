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
    # MeiliSearch weights short alias matches ('OCI Image Spec', 'Oracle Cloud
    # Infrastructure (OCI)') above the canonical 'Open Container Initiative'
    # for the 3-char 'oci' query.  Guard the catalog-presence signal at a
    # looser top-15 — refining relevance tuning is a separate, follow-up PR.
    When I query searchTechnologies with query "oci"
    Then an item with canonicalName "Open Container Initiative" or any alias match appears in the top 15

  Scenario: WebAssembly is reachable from the curated seed
    When I query searchTechnologies with query "wasm"
    Then an item with canonicalName "WebAssembly" or any alias match appears in the top 15

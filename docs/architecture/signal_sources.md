# Signal source contracts

This page is the reference for how every external source TechPulse ingests is
classified and stored. Not every source is a trend. Not every source is
label-eligible. Treating a point-in-time snapshot as a weekly time-series is
exactly the mis-classification that produced the 2026-04 shadow-ranker
all-zero-scores bug: GH Archive's single-hour ingest was being written into
`trend_metric`, its lone 2025-04-14 bucket then became the anchor for
`MAX(trend_metric.timestamp)`, the label window landed in a data void where no
HN rows existed, and every training label collapsed to zero. Before adding a
new source, decide which row of the taxonomy below it belongs in, then wire
the ingest to the matching storage table. When in doubt, pick snapshot — a
snapshot can be promoted to a trend later once backfill lands, but corrupting
the trend table is expensive to undo.

## Taxonomy

| Source               | Kind             | Storage table               | Temporal granularity        | Label-eligible? | Feature-eligible? | Missing means...                                                        |
| -------------------- | ---------------- | --------------------------- | --------------------------- | --------------- | ----------------- | ----------------------------------------------------------------------- |
| `hn`                 | trend            | `trend_metric`              | weekly buckets, 2006–2023   | yes             | yes               | we did not see mentions this week — treat as zero count                 |
| `gh_archive`         | snapshot         | `entity_snapshot_signal`    | single hour (today)         | no              | yes               | we did not observe activity in that hour — absence, not a zero          |
| `gh_archive` rolling | trend (planned)  | `trend_metric`              | hourly → rolled to weekly   | yes             | yes               | see `hn`; promotion tracked in `tech-pulse-b2k`                         |
| `user_event`         | behavior         | `user_event`                | per-event `occurred_at`     | yes (weighted)  | yes               | user has not clicked/dwelled/searched — engagement signal is zero       |
| `wikidata`           | curated          | `technology` + `technology_alias` | refreshed ad hoc      | no              | no (attributes)   | entity is absent from Wikidata — may still exist in other sources       |
| `curated`            | curated          | `technology` (seeded)       | manual                      | no              | no (attributes)   | hand-curated entry missing — usually intentional                        |
| `so_survey` (planned)| snapshot         | `entity_snapshot_signal`    | annual snapshot             | no              | yes               | entity was not in the annual survey                                     |
| `hn_firebase` (planned) | trend         | `trend_metric`              | live daily-to-weekly        | yes             | yes               | augments HN past the HF-dataset mid-2023 cutoff (`tech-pulse-lo9`)      |
| `depends_on` / `deps.dev` | trend (current) | `trend_metric`         | snapshot per run            | yes             | yes               | dependency graph had no edge; weight TBD (`graph-quality-depsdev-weight`) |

Kinds defined:

- **trend** — dense time-series with many buckets per entity. Safe to anchor label windows against. Columns: `timestamp` (bucket start), `metric_type`, `value`.
- **snapshot** — one or a handful of observations per entity, no dense time axis. Features only, never label anchor. Columns: `observed_at` (when the thing happened), `available_at` (when we learned it), `source`, `signal_type`.
- **behavior** — per-event signals on an arbitrary time axis (not pre-bucketed). Flows into labels via a weighted window query, not via `MAX(timestamp)`.
- **curated** — static attributes (aliases, categories, URLs). Not a signal; feeds entity resolution and display.

## Adding a new source

1. **Declare the kind and eligibility** before writing code. Add a row to the table above in the same PR that introduces the ingest.
2. **Write the ingest so it produces typed signals** — dataframe columns that match the storage-table schema of the declared kind. Don't reuse `trend_metric` for a snapshot or a snapshot table for a true time-series.
3. **Emit `data/coverage/<source>.json`** at the end of the ingest step (rows ingested, entities covered, min/max `observed_at`, `available_at`). The coverage gate reads this to catch silent drops.
4. **Update `source_contract` in this doc**; if the source has a distinct failure mode or upstream quirk (hourly-only, annual-only, cutoff date, auth requirement), record it under "Missing means…".
5. **Confirm no test regressions**: existing `trend_metric` invariants (no snapshot leakage, dense tail anchor) must still hold; run `pytest` on the pipeline and `./gradlew :services:entity-catalog:test` for schema/migration.

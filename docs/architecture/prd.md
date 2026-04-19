# TechPulse — Product Requirements Document

> **Status:** Draft — Seeking Feedback
> **Last Updated:** 2026-04-17
> **Related:** [Technical Spec](./system-architecture.md) · [MVP Plan](../operations/bootstrap-plan.md)

---

## 1. Context & Problem Statement

### Research Goal

> Define TechPulse as a small-scale, interview-friendly version of a hyperscale recommendation platform for technical content discovery. The project should demonstrate modern recommendation-system architecture: event/lake-first data foundation, multi-stage retrieval and ranking, feedback-driven session/profile learning, and serving projections optimized for product latency.

TechPulse is a **source-agnostic, adaptive technology recommendation platform**. GitHub, Hacker News, Stack Overflow, package registries, and similar sources are example inputs — not fixed product boundaries. The architecture emulates hyperscale recommender systems at MVP scale: raw source records and user behavior events are preserved first, canonical entities and features are derived next, and serving projections are kept separate from raw/curated artifacts to support low-latency recommendation serving.

### The Problem

Engineers, architects, and technical leaders spend enormous effort tracking technology trends across fragmented sources — GitHub trending, Hacker News, blog posts, conference talks, package registries, and peer conversations. There is **no single system** that:

- Aggregates decade-scale public ecosystem signals into a unified view
- Ranks technologies by *durability*, not just hype
- Personalizes recommendations to the user's current skills and intent
- Explains *why* a technology is worth learning, evaluating, or watching

### Why Now

- Public datasets (GH Archive, HN snapshots, SO surveys) are mature enough to build a deterministic corpus
- Embedding + vector search makes semantic intent matching practical at low cost
- LLM-as-controller (not LLM-in-hot-path) is a proven pattern for explainability
- The AI infrastructure boom has created massive demand for technology navigation

### Business Impact

- **Interview portfolio:** Demonstrates production-grade Java microservices, ranking systems, streaming architecture, and ML pipelines in one coherent product
- **Community value:** If open-sourced, fills a gap no existing product addresses well (ThoughtWorks Radar is manual and quarterly; StackShare is self-reported and noisy)

---

## 2. Target Users & Personas

| Persona | Example | Primary Intent |
|---------|---------|----------------|
| **Senior Backend Engineer** | Java dev exploring AI infra | "What should I learn next?" |
| **Architect / Staff IC** | Evaluating workflow engines | "Compare Temporal vs Airflow vs Dagster" |
| **Platform Engineer** | Building internal dev platform | "What's rising in the K8s ecosystem?" |
| **CTO / Founder** | Making stack bets for a startup | "Durable vs trendy — help me shortlist" |
| **Developer Advocate / Analyst** | Writing trend reports | "Show me breakout technologies with evidence" |

### User Intent Modes

The system must detect and adapt to distinct intent modes:

1. **Learn** — Broad discovery ("What should I learn next?")
2. **Compare** — Side-by-side evaluation ("Temporal vs Airflow")
3. **Evaluate** — Decision-making with constraints ("Best vector DB for Java stack")
4. **Monitor** — Ongoing watchlist tracking ("Alert me if Qdrant accelerates")

---

## 3. Core Value Proposition

> TechPulse does not just say what is popular. It explains: **long-term trend, recent acceleration, ecosystem health, adjacency to your skills, maturity risk, and why it was recommended.**

### Differentiation

| Capability | ThoughtWorks Radar | StackShare | TechPulse |
|------------|--------------------|-----------|-----------|
| Trend data depth | Quarterly, manual | Self-reported | 10yr public signals |
| Personalization | None | Tag-based | Behavioral + semantic |
| Explainability | Expert prose | None | Evidence-backed AI |
| Freshness | Quarterly | Stale | Near-real-time streaming |
| Ecosystem health | Qualitative | None | Quantitative features |

---

## 4. User Stories (Priority-Ordered)

### P0 — Must Have for MVP

| ID | User Story | Acceptance Criteria |
|----|-----------|---------------------|
| US-1 | As a senior engineer, I want to search for a technology and see its trend profile | Trend chart, ecosystem health score, category, and related technologies displayed |
| US-2 | As an architect, I want to compare 2-3 technologies side-by-side | Comparison view with trend momentum, health metrics, and tradeoff summary |
| US-3 | As a user, I want recommendations based on a technology I'm exploring | "Related" and "You might also consider" panels with ranked suggestions |
| US-6 | As a decision-maker, I want to understand *why* something was recommended | Each recommendation includes source-backed explanation |

### P1 — Second Release

| ID | User Story | Acceptance Criteria |
|----|-----------|---------------------|
| US-4 | As a returning visitor, I want recommendations to improve based on my searches and clicks | Session-aware reranking using first-party behavioral signals |
| US-5 | As a user monitoring a fast-moving area, I want results to react to fresh signals | Streaming signal updates within one refresh cycle |
| US-8 | As a user, I want the system to understand my intent mode (learn/compare/evaluate/monitor) | UI and ranking adapts based on detected intent |
| US-11 | As a user, I want to see rising alternatives to technologies I already use | "Alternatives" panel with evidence for acceleration/deceleration |

### P2 — Polish

| ID | User Story | Acceptance Criteria |
|----|-----------|---------------------|
| US-7 | As a user, I want to save technologies to a watchlist | Persistent watchlist with delta tracking between visits |
| US-9 | As a CTO, I want recommendations balancing momentum, maturity, and risk | Safety features (hype penalty, abandonment penalty) visibly affect rankings |
| US-10 | As the builder, I want to prove the recommender is improving | Offline eval pipeline with nDCG, diversity, and stability metrics |

---

## 5. Success Metrics

### Product Metrics (Contra-metrics in parentheses)

| Metric | Target | Contra-metric |
|--------|--------|---------------|
| Recommendation relevance (nDCG@10) | > 0.65 on benchmark set | (Diversity doesn't drop below 0.4) |
| Explanation trust score | > 70% "helpful" on curated eval | (Latency stays under SLA) |
| Trend freshness | Streaming signals reflected within 1 refresh cycle | (Stability — no erratic ranking flips) |
| Entity coverage | > 500 canonical technologies at launch | (Quality — no orphan or junk entities) |
| Comparison usefulness | Side-by-side covers > 80% of top-500 technologies | (Accuracy of health metrics) |

### Technical Metrics

| Metric | Target |
|--------|--------|
| GraphQL gateway P99 latency | < 200ms for discovery queries |
| Ranking service P99 latency | < 100ms |
| Batch pipeline turnaround | < 2 hours for full refresh |
| Streaming signal lag | < 60s from event to feature update |
| LLM usage cost | Tracked per-request; throttled to budget ceiling |

---

## 6. Scope & Non-Goals

### In Scope (MVP)

- Source-agnostic ingestion of public technical ecosystem signals.
- Raw source artifact preservation before canonical normalization.
- Canonical technology/entity catalog derived from curated public datasets.
- Serving projections for search, vector retrieval, trend lookup, graph lookup, and recommendation ranking.
- Multi-stage recommendation pipeline: candidate generation, deterministic ranking, diversification, and traceable reasons.
- Minimal first-party behavior capture: search, click/view, and session identity.
- Session-aware feedback loop where at least one behavior signal affects later recommendations.
- GraphQL API for discovery queries.
- Web UI with search, browse, compare, recommendation, and analytics event capture.
- Source-backed explanations, optional and outside the ranking hot path.
- OpenAI-compatible LLM integration for explanation (throttled, async, not in ranking path).

### Explicitly Out of Scope (MVP)

- Chatbot-first recommendation experience.
- Production lakehouse implementation (Iceberg, Hudi, Delta Lake).
- Learned ranker or online model training in the initial deterministic MVP.
- User accounts / authentication (anonymous-first).
- Full-text search over Stack Overflow posts.
- Job posting data integration.
- Mobile-native apps.
- Multi-tenant SaaS features.
- Real-time collaborative features.
- Production-grade A/B testing infrastructure.
- Accessibility / i18n (portfolio project scope).

---

## 7. Assumptions & Risks

### Assumptions

| ID | Assumption | Validation Plan |
|----|-----------|-----------------|
| A1 | Public datasets provide sufficient signal for meaningful trend analysis | Validate with 50 manually-judged technologies |
| A2 | Entity resolution quality is "good enough" with Wikidata + heuristics | Measure precision/recall on 200 alias pairs |
| A3 | Heuristic ranking beats random/popularity-only baseline | Offline eval before building learned ranker |
| A4 | Users find evidence-backed explanations more trustworthy than opaque scores | Qualitative eval on 20 explanation samples |

### Risks

| ID | Risk | Severity | Mitigation |
|----|------|----------|------------|
| R1 | Entity resolution quality too low — duplicates or missed aliases | High | Start with curated seed list; iterate. Gate: precision must be > 80% before proceeding |
| R2 | Public data too noisy for reliable trend features | High | Use multiple sources for cross-validation; add confidence scores |
| R3 | Scope creep — too many data sources before core ranking works | Medium | Strict phase gates; only add sources when previous phase delivers |
| R4 | LLM explanation latency blows the latency budget | Medium | LLM is async/optional, not in critical ranking path; throttle + metrics |
| R5 | Infrastructure capacity insufficient | Low | Start lean; measure actual load; scale only what's slow |

---

## 8. Dependencies

| Dependency | Status | Risk |
|------------|--------|------|
| GitHub metadata snapshot (Hugging Face) | Available | Low |
| GH Archive | Available | Low — need to curate time windows |
| Stack Overflow Survey CSVs | Available | Low |
| Hacker News snapshot | Available | Low |
| Deps.dev / package metadata | Available | Medium — API rate limits |
| Wikidata tech subset | Available | Low |
| Home-lab infrastructure (Postgres, Redis, Redpanda) | Setup needed | Low — start minimal, grow as needed |

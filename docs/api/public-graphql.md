> **Generated snapshot.** The authoritative public GraphQL schema lives in
> [services/gateway/src/main/resources/schema/schema.graphqls](../../services/gateway/src/main/resources/schema/schema.graphqls).
> If this document drifts, update the authoritative source first, then regenerate or rewrite this snapshot.

## Public GraphQL API

TechPulse exposes a single public GraphQL endpoint at `/graphql` (proxied via the DGS Gateway).

### Queries

```graphql
type Query {
  healthCheck: String
  searchTechnologies(query: String!, limit: Int = 10, rerank: Boolean = false): TechnologySearchResult
  discoverTechnologies(input: DiscoverInput): DiscoveryResult
  getTrendSeries(entityId: ID!, window: TrendWindowInput!): TrendSeriesResult
  getRelatedTechnologies(entityId: ID!, first: Int = 10): RelatedTechResult
}
```

Search and Discover accept `rerank: true` for an optional [cross-encoder pass](../../services/reranker/README.md).
When enabled, the gateway ranks up to 50 candidates before applying the requested limit.
For Search it also answers a multi-word query by meaning when nothing contains the whole text.
A null `rerankScore` indicates that the pass was skipped or unavailable.
The original scores still refer to the first stage.

### Schema Version

```graphql
type SchemaVersion {
  version: String!
  activeFeatureSet: String!
  activeTaxonomyVersion: String!
}
```

### Search

```graphql
type TechnologySearchResult {
  items: [TechnologyHit!]!
  totalCount: Int!
  schemaVersion: SchemaVersion
}

type TechnologyHit {
  rerankScore: Float
  technology: Technology!
  lexicalScore: Float
  semanticScore: Float
  matchedAliases: [String!]
}
```

### Technology Entity

```graphql
# category and maturity are taxonomy_term.term_key refs, not hard-coded enums
type Technology {
  id: ID!
  name: String!
  canonicalName: String!
  aliases: [String!]!
  category: String
  maturity: String
  description: String
  homepageUrl: String
  repositoryUrl: String
  qualityScore: Float
  trendSummary: TrendSummary
  graphSummary: GraphSummary
}

type TrendSummary {
  breakoutScore: Float
  momentumScore: Float
  freshnessScore: Float
  growthScore: Float
}

type GraphSummary {
  pagerank: Float
  bridgeScore: Float
  communityId: String
  relatedCount: Int
}
```

### Discovery / Recommendation

```graphql
input DiscoverInput {
  rerank: Boolean = false
  query: String
  entityIds: [ID!]
  limit: Int = 20
  includeExplanation: Boolean = false
  debug: Boolean = false
  # Optional: derived from request cookies in production; use for local testing
  visitorId: String
  sessionId: String
}

type DiscoveryResult {
  items: [RecommendedTech!]!
  metadata: DiscoveryMetadata!
}

type RecommendedTech {
  rerankScore: Float
  technology: Technology!
  score: Float!
  rank: Int!
  # reasonCodes: registry-backed taxonomy_term term_key refs (e.g., 'trending', 'popular', 'semantic_match')
  reasonCodes: [String!]!
  explanation: Explanation
  # Only populated when DiscoverInput.debug = true
  debug: RankingDebugInfo
}

type Explanation {
  summary: String!
  bullets: [String!]!
}

type DiscoveryMetadata {
  requestId: ID!
  rankingPolicyVersion: String
  featureSetVersion: String
  generatedAt: String!
}
```

### Debug Trace

```graphql
type RankingDebugInfo {
  candidateSources: [String!]!
  featureValues: [FeatureValue!]!
  scoreBreakdown: [ScoreComponent!]!
}

type FeatureValue {
  name: String!
  value: Float!
}

type ScoreComponent {
  name: String!
  weight: Float!
  contribution: Float!
}
```

### Trend Series

```graphql
input TrendWindowInput {
  from: String!
  to: String!
  granularity: String!
}

type TrendSeriesResult {
  entityId: ID!
  points: [TrendPoint!]!
  schemaVersion: SchemaVersion
}

type TrendPoint {
  ts: String!
  value: Float!
}
```

### Related Technologies

```graphql
type RelatedTechResult {
  items: [RelatedTech!]!
  schemaVersion: SchemaVersion
}

# relationType uses taxonomy_term term_key (e.g., 'depends_on', 'used_with')
type RelatedTech {
  technology: Technology!
  relationType: String!
  strength: Float!
}
```

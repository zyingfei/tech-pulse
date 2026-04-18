> Stale/generated snapshot. The authoritative public GraphQL schema lives in
> [services/gateway/src/main/resources/schema/schema.graphqls](/Users/yingfei/Documents/playground/tech-pulse/services/gateway/src/main/resources/schema/schema.graphqls).
> If this document drifts, regenerate it or update it from that schema before
> relying on it for implementation.

## 8.2 GraphQL schema draft

```graphql
type Query {
  searchEntities(input: SearchEntitiesInput!): SearchEntitiesResult!
  getEntity(id: ID!): Entity
  discoverTechnologies(input: DiscoverTechnologiesInput!): RecommendationResult!
  getTrendSeries(entityId: ID!, window: TrendWindowInput!): TrendSeries!
  getRelatedTechnologies(entityId: ID!, first: Int = 10): RelatedTechnologyConnection!
  getExplanation(input: ExplanationInput!): ExplanationResult!
}

input SearchEntitiesInput {
  query: String!
  limit: Int = 10
  includeSemantic: Boolean = true
  categories: [String!]
}

input DiscoverTechnologiesInput {
  query: String
  entityIds: [ID!]
  userContext: UserContextInput
  limit: Int = 20
  explain: Boolean = false
  debug: Boolean = false
}

input UserContextInput {
  sessionId: String
  recentSearches: [String!]
  recentEntityIds: [ID!]
  preferredCategories: [String!]
}

input TrendWindowInput {
  from: DateTime!
  to: DateTime!
  granularity: TrendGranularity!
}

input ExplanationInput {
  entityId: ID!
  recommendationContext: RecommendationContextInput!
}

input RecommendationContextInput {
  query: String
  comparedEntityIds: [ID!]
}

type SearchEntitiesResult {
  items: [EntitySearchHit!]!
}

type EntitySearchHit {
  entity: Entity!
  lexicalScore: Float
  semanticScore: Float
  matchedAliases: [String!]
}

type RecommendationResult {
  items: [RecommendedTechnology!]!
  metadata: RecommendationMetadata!
}

type RecommendedTechnology {
  entity: Entity!
  score: Float!
  rank: Int!
  reasonCodes: [String!]!
  explanation: StructuredExplanation
  debug: RankingDebugInfo
}

type RecommendationMetadata {
  requestId: ID!
  rankingPolicyVersion: String!
  modelVersion: String
  generatedAt: DateTime!
}

type Entity {
  id: ID!
  canonicalName: String!
  aliases: [String!]!
  category: String
  description: String
  homepageUrl: String
  repositoryUrl: String
  trendSummary: TrendSummary
  graphSummary: GraphSummary
}

type TrendSummary {
  breakoutScore: Float
  momentumScore: Float
  freshnessScore: Float
  discussionVelocity: Float
}

type GraphSummary {
  pagerank: Float
  bridgeScore: Float
  communityId: String
  relatedCount: Int
}

type TrendSeries {
  entityId: ID!
  points: [TrendPoint!]!
}

type TrendPoint {
  ts: DateTime!
  value: Float!
}

type RelatedTechnologyConnection {
  items: [RelatedTechnology!]!
}

type RelatedTechnology {
  entity: Entity!
  relationType: String!
  strength: Float!
}

type StructuredExplanation {
  summary: String!
  bullets: [String!]!
  evidence: [ExplanationEvidence!]!
}

type ExplanationEvidence {
  type: String!
  key: String!
  value: String!
}

type RankingDebugInfo {
  candidateSource: [String!]!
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

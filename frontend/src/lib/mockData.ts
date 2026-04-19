import type { SearchTechnologiesQuery } from '../generated/graphql';

type SearchResult = NonNullable<SearchTechnologiesQuery['searchTechnologies']>;
type SearchHit = SearchResult['items'][number];

function technologyHit(
  technology: SearchHit['technology'],
  lexicalScore: number,
  semanticScore: number,
  matchedAliases: string[]
): SearchHit {
  return {
    technology,
    lexicalScore,
    semanticScore,
    matchedAliases,
  };
}

const MOCK_HITS: SearchHit[] = [
  technologyHit(
    {
      id: 'kubernetes',
      name: 'Kubernetes',
      canonicalName: 'Kubernetes',
      aliases: ['k8s', 'kube'],
      category: 'platform',
      maturity: 'mature',
      description: 'Open-source orchestration platform for containerized workloads.',
      homepageUrl: 'https://kubernetes.io',
      repositoryUrl: 'https://github.com/kubernetes/kubernetes',
      qualityScore: 0.98,
      trendSummary: {
        breakoutScore: 0.76,
        momentumScore: 0.84,
        freshnessScore: 0.61,
        growthScore: 0.79,
      },
      graphSummary: {
        pagerank: 0.91,
        bridgeScore: 0.66,
        communityId: 'infra-platform',
        relatedCount: 24,
      },
    },
    0.98,
    0.94,
    ['k8s']
  ),
  technologyHit(
    {
      id: 'temporal',
      name: 'Temporal',
      canonicalName: 'Temporal',
      aliases: ['temporal.io'],
      category: 'workflow',
      maturity: 'growing',
      description: 'Durable workflow orchestration platform with built-in retries and state.',
      homepageUrl: 'https://temporal.io',
      repositoryUrl: 'https://github.com/temporalio/temporal',
      qualityScore: 0.91,
      trendSummary: {
        breakoutScore: 0.69,
        momentumScore: 0.77,
        freshnessScore: 0.72,
        growthScore: 0.73,
      },
      graphSummary: {
        pagerank: 0.74,
        bridgeScore: 0.61,
        communityId: 'workflow-engine',
        relatedCount: 19,
      },
    },
    0.89,
    0.88,
    []
  ),
  technologyHit(
    {
      id: 'opentelemetry',
      name: 'OpenTelemetry',
      canonicalName: 'OpenTelemetry',
      aliases: ['otel'],
      category: 'observability',
      maturity: 'growing',
      description: 'Observability framework for traces, metrics, and logs.',
      homepageUrl: 'https://opentelemetry.io',
      repositoryUrl: 'https://github.com/open-telemetry',
      qualityScore: 0.96,
      trendSummary: {
        breakoutScore: 0.73,
        momentumScore: 0.79,
        freshnessScore: 0.83,
        growthScore: 0.77,
      },
      graphSummary: {
        pagerank: 0.78,
        bridgeScore: 0.69,
        communityId: 'observability',
        relatedCount: 27,
      },
    },
    0.84,
    0.81,
    ['otel']
  ),
  technologyHit(
    {
      id: 'react',
      name: 'React',
      canonicalName: 'React',
      aliases: ['reactjs'],
      category: 'frontend',
      maturity: 'mature',
      description: 'UI library for component-driven product surfaces.',
      homepageUrl: 'https://react.dev',
      repositoryUrl: 'https://github.com/facebook/react',
      qualityScore: 0.97,
      trendSummary: {
        breakoutScore: 0.58,
        momentumScore: 0.68,
        freshnessScore: 0.48,
        growthScore: 0.63,
      },
      graphSummary: {
        pagerank: 0.86,
        bridgeScore: 0.44,
        communityId: 'frontend',
        relatedCount: 21,
      },
    },
    0.72,
    0.74,
    ['reactjs']
  ),
];

function scoreForQuery(query: string, hit: SearchHit): number {
  const lowered = query.toLowerCase();
  const haystack = [
    hit.technology.name,
    hit.technology.canonicalName,
    hit.technology.description ?? '',
    ...(hit.technology.aliases ?? []),
  ]
    .join(' ')
    .toLowerCase();

  if (haystack.includes(lowered)) {
    return 1;
  }

  return 0;
}

export function mockSearchTechnologies(
  query: string,
  limit: number
): SearchResult {
  const normalized = query.trim();
  const filtered = MOCK_HITS.filter((hit) => scoreForQuery(normalized, hit) > 0);
  const ranked = (filtered.length > 0 ? filtered : MOCK_HITS)
    .slice()
    .sort((left, right) => (right.lexicalScore ?? 0) - (left.lexicalScore ?? 0))
    .slice(0, limit);

  return {
    items: ranked,
    totalCount: ranked.length,
    schemaVersion: {
      version: 'v1',
      activeFeatureSet: 'ui-first-mock',
      activeTaxonomyVersion: 'taxonomy-term-v1',
    },
  };
}


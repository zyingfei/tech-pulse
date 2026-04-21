import { GraphQLClient } from 'graphql-request';
import {
  SearchTechnologiesDocument,
  type SearchTechnologiesQuery,
  DiscoverTechnologiesDocument,
  type DiscoverTechnologiesQuery,
  RecordAnalyticsEventDocument,
  type RecordAnalyticsEventMutationVariables,
  TrendingNowDocument,
  type TrendingNowQuery,
  CompareTechnologiesDocument,
  type CompareTechnologiesQuery,
  GetRelatedTechnologiesDocument,
  type GetRelatedTechnologiesQuery,
  GetTrendSeriesDocument,
  type GetTrendSeriesQuery,
} from '../generated/graphql';
import { mockSearchTechnologies } from './mockData';

export type DiscoverResult = NonNullable<DiscoverTechnologiesQuery['discoverTechnologies']>;
export type DiscoveredTech = DiscoverResult['items'][number];

export type TrendingNowResult = NonNullable<TrendingNowQuery['trendingNow']>;
export type CompareResult = NonNullable<CompareTechnologiesQuery['compareTechnologies']>;
export type RelatedTechResult = NonNullable<GetRelatedTechnologiesQuery['getRelatedTechnologies']>;
export type TrendSeriesResult = NonNullable<GetTrendSeriesQuery['getTrendSeries']>;

export type SearchExecution = {
  data: SearchTechnologiesQuery;
  source: 'live' | 'mock';
};

function endpoint(): string {
  const envEndpoint = import.meta.env.VITE_GRAPHQL_ENDPOINT?.trim();
  
  // If we have a full URL, use it
  if (envEndpoint && (envEndpoint.startsWith('http://') || envEndpoint.startsWith('https://'))) {
    return envEndpoint;
  }
  
  // Fallback to relative path or default, but make it absolute for the URL constructor if needed
  const path = envEndpoint || '/graphql';
  
  if (typeof window !== 'undefined') {
    return new URL(path, window.location.origin).href;
  }
  
  return `http://localhost:8080${path.startsWith('/') ? '' : '/'}${path}`;
}

export async function searchTechnologies(
  query: string,
  limit: number
): Promise<SearchExecution> {
  const trimmed = query.trim();
  const client = new GraphQLClient(endpoint());

  try {
    const data = await client.request(SearchTechnologiesDocument, {
      query: trimmed,
      limit,
    });
    return { data, source: 'live' };
  } catch (error) {
    if (import.meta.env.DEV && import.meta.env.VITE_ENABLE_MOCK_FALLBACK === 'true') {
      console.warn('[tp frontend] falling back to mock search results', error);
      return {
        data: {
          searchTechnologies: mockSearchTechnologies(trimmed, limit),
        },
        source: 'mock',
      };
    }

    throw error;
  }
}

export async function discoverTechnologies(
  query: string,
  sessionId: string,
  visitorId: string,
  limit: number = 10,
  debug: boolean = false,
  seedEntityIds: string[] = [],
): Promise<DiscoverResult> {
  const client = new GraphQLClient(endpoint());
  // includeExplanation=true unlocks `items[*].explanation` so the UI can render
  // reason bullets; without it the resolver returns null for the whole object.
  // entityIds seeds the candidate pool — without it the backend falls back to
  // top-by-quality and discovery looks identical regardless of query text.
  const data = await client.request(DiscoverTechnologiesDocument, {
    input: {
      query,
      entityIds: seedEntityIds.length > 0 ? seedEntityIds : undefined,
      sessionId,
      visitorId,
      limit,
      debug,
      includeExplanation: true,
    },
  });
  return data.discoverTechnologies!;
}

export async function sendAnalyticsEventRaw(
  vars: RecordAnalyticsEventMutationVariables,
): Promise<void> {
  const client = new GraphQLClient(endpoint());
  await client.request(RecordAnalyticsEventDocument, vars);
}

export async function fetchTrendingNow(category?: string, limit = 10): Promise<TrendingNowResult> {
  const client = new GraphQLClient(endpoint());
  const data = await client.request(TrendingNowDocument, { category, limit });
  return data.trendingNow!;
}

export async function fetchCompareTechnologies(ids: string[]): Promise<CompareResult> {
  const client = new GraphQLClient(endpoint());
  const data = await client.request(CompareTechnologiesDocument, { ids });
  return data.compareTechnologies!;
}

export async function fetchRelatedTechnologies(entityId: string, first = 6): Promise<RelatedTechResult | null> {
  try {
    const client = new GraphQLClient(endpoint());
    const data = await client.request(GetRelatedTechnologiesDocument, { entityId, first });
    return data.getRelatedTechnologies ?? null;
  } catch {
    return null; // resolver may not be deployed yet
  }
}

export async function fetchTrendSeries(
  entityId: string,
  from: string,
  to: string,
  granularity = 'day',
): Promise<TrendSeriesResult | null> {
  try {
    const client = new GraphQLClient(endpoint());
    const data = await client.request(GetTrendSeriesDocument, {
      entityId,
      window: { from, to, granularity },
    });
    return data.getTrendSeries ?? null;
  } catch {
    return null;
  }
}

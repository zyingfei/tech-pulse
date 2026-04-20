import { GraphQLClient } from 'graphql-request';
import {
  SearchTechnologiesDocument,
  type SearchTechnologiesQuery,
  DiscoverTechnologiesDocument,
  type DiscoverTechnologiesQuery,
  RecordAnalyticsEventDocument,
  type RecordAnalyticsEventMutationVariables,
} from '../generated/graphql';
import { mockSearchTechnologies } from './mockData';

export type DiscoverResult = NonNullable<DiscoverTechnologiesQuery['discoverTechnologies']>;
export type DiscoveredTech = DiscoverResult['items'][number];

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
): Promise<DiscoverResult> {
  const client = new GraphQLClient(endpoint());
  const data = await client.request(DiscoverTechnologiesDocument, {
    input: { query, sessionId, visitorId, limit, debug },
  });
  return data.discoverTechnologies!;
}

export async function recordAnalyticsEvent(
  vars: RecordAnalyticsEventMutationVariables,
): Promise<void> {
  try {
    const client = new GraphQLClient(endpoint());
    await client.request(RecordAnalyticsEventDocument, vars);
  } catch {
    // fire-and-forget — analytics failures must not break the UI
  }
}

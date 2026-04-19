import { GraphQLClient } from 'graphql-request';
import {
  SearchTechnologiesDocument,
  type SearchTechnologiesQuery,
} from '../generated/graphql';
import { mockSearchTechnologies } from './mockData';

export type SearchExecution = {
  data: SearchTechnologiesQuery;
  source: 'live' | 'mock';
};

function endpoint(): string {
  return import.meta.env.VITE_GRAPHQL_ENDPOINT?.trim() || 'http://localhost:8080/graphql';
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


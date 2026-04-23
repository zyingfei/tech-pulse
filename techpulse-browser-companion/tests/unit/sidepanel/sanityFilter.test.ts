import { describe, expect, it } from 'vitest';
import { applySanityFilter } from '../../../src/sidepanel/state/sanityFilter';
import { DEFAULT_SANITY_FILTER_CONFIG } from '../../../src/shared/contracts/config';
import type { BrowserAnnotationResponse } from '../../../src/shared/contracts/annotate';

const createResponse = (overrides: Partial<BrowserAnnotationResponse> = {}): BrowserAnnotationResponse => ({
  headStatus: 'complete',
  pageEntities: [],
  alternatives: [],
  graphRelations: [],
  bridgeSuggestions: [],
  memoryRecall: [],
  searchLinks: [],
  recommendations: [],
  metadata: {
    requestId: 'req-123',
    generatedAt: '2026-04-22T12:00:00Z',
    surfaceScope: 'browser_sidepanel',
    modelFamily: 'browser_ranker',
    modelVersion: '2026.04.22',
    scorerFallback: false,
  },
  ...overrides,
});

describe('applySanityFilter', () => {
  it('suppresses weak low-diversity responses', () => {
    const result = applySanityFilter(
      createResponse({
        pageEntities: [{ id: 'e1', label: 'React', score: 0.2, description: 'desc', source: 'backend' }],
      }),
      DEFAULT_SANITY_FILTER_CONFIG,
      { enabled: true, shape: 'article_like' },
    );

    expect(result.suppressed).toBe(true);
    expect(result.topEntityScore).toBe(0.2);
    expect(result.resultDiversity).toBe(1);
  });

  it('uses stricter score thresholds for list-like coherent pages', () => {
    const response = createResponse({
      pageEntities: [{ id: 'e1', label: 'React', score: 0.45, description: 'desc', source: 'backend' }],
    });

    const articleLike = applySanityFilter(response, DEFAULT_SANITY_FILTER_CONFIG, {
      enabled: true,
      shape: 'article_like',
    });
    const listLike = applySanityFilter(response, DEFAULT_SANITY_FILTER_CONFIG, {
      enabled: true,
      shape: 'list_like_coherent',
    });

    expect(articleLike.suppressed).toBe(false);
    expect(listLike.suppressed).toBe(true);
    expect(listLike.appliedMinTopEntityScore).toBe(0.5);
  });

  it('bypasses suppression when the feature flag is disabled', () => {
    const result = applySanityFilter(
      createResponse({
        pageEntities: [{ id: 'e1', label: 'React', score: 0.2, description: 'desc', source: 'backend' }],
      }),
      DEFAULT_SANITY_FILTER_CONFIG,
      { enabled: false, shape: 'article_like' },
    );

    expect(result.suppressed).toBe(false);
  });
});

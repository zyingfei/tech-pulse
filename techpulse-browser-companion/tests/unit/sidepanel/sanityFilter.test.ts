import { describe, expect, it } from 'vitest';
import { applySanityFilter } from '../../../src/sidepanel/state/sanityFilter';
import { DEFAULT_SANITY_FILTER_CONFIG } from '../../../src/shared/contracts/config';
import type { BrowserAnnotationResponse } from '../../../src/shared/contracts/annotate';
import type { CaptureDiagnostics } from '../../../src/shared/contracts/debug';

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

const createCapture = (
  kind: CaptureDiagnostics['kind'],
  overrides: Partial<Omit<CaptureDiagnostics, 'kind' | 'signals'>> & {
    signals?: Partial<CaptureDiagnostics['signals']>;
  } = {},
): CaptureDiagnostics => ({
  kind,
  reason: 'test_capture',
  confidence: 0.9,
  ...overrides,
  signals: {
    titleWordCount: 3,
    visibleTextLength: 1800,
    selectedTextLength: 0,
    headingCount: 3,
    linkCount: 4,
    textPerLinkRatio: 450,
    articleLength: 1500,
    articleTextLength: 1800,
    isProbablyReaderable: true,
    parseSucceeded: true,
    ...overrides.signals,
  },
});

describe('applySanityFilter', () => {
  it('suppresses weak low-diversity responses', () => {
    const result = applySanityFilter(
      createResponse({
        pageEntities: [{ id: 'e1', label: 'React', score: 0.2, description: 'desc', source: 'backend' }],
      }),
      DEFAULT_SANITY_FILTER_CONFIG,
      { enabled: true, shape: 'article_like', capture: null },
    );

    expect(result.suppressed).toBe(true);
    expect(result.reason).toBe('weak_top_entity_uncorroborated');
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
      capture: null,
    });
    const listLike = applySanityFilter(response, DEFAULT_SANITY_FILTER_CONFIG, {
      enabled: true,
      shape: 'list_like_coherent',
      capture: null,
    });

    expect(articleLike.suppressed).toBe(false);
    expect(listLike.suppressed).toBe(true);
    expect(listLike.appliedMinTopEntityScore).toBe(0.55);
  });

  it('uses a 0.30 floor for coherent article captures on article-like pages', () => {
    const result = applySanityFilter(
      createResponse({
        pageEntities: [{ id: 'e1', label: 'React', score: 0.35, description: 'desc', source: 'backend' }],
      }),
      DEFAULT_SANITY_FILTER_CONFIG,
      {
        enabled: true,
        shape: 'article_like',
        capture: createCapture('coherent_article'),
      },
    );

    expect(result.suppressed).toBe(false);
    expect(result.reason).toBe('none');
    expect(result.appliedMinTopEntityScore).toBe(0.3);
    expect(result.captureKind).toBe('coherent_article');
  });

  it('keeps the 0.40 floor for thin captures on article-like pages', () => {
    const result = applySanityFilter(
      createResponse({
        pageEntities: [{ id: 'e1', label: 'React', score: 0.35, description: 'desc', source: 'backend' }],
      }),
      DEFAULT_SANITY_FILTER_CONFIG,
      {
        enabled: true,
        shape: 'article_like',
        capture: createCapture('thin_capture'),
      },
    );

    expect(result.suppressed).toBe(true);
    expect(result.reason).toBe('thin_capture_uncorroborated');
    expect(result.appliedMinTopEntityScore).toBe(0.4);
    expect(result.captureKind).toBe('thin_capture');
  });

  it('bypasses suppression when the feature flag is disabled', () => {
    const result = applySanityFilter(
      createResponse({
        pageEntities: [{ id: 'e1', label: 'React', score: 0.2, description: 'desc', source: 'backend' }],
      }),
      DEFAULT_SANITY_FILTER_CONFIG,
      { enabled: false, shape: 'article_like', capture: null },
    );

    expect(result.suppressed).toBe(false);
  });

  it('suppresses broad hub captures when the top entity is weakly supported', () => {
    const result = applySanityFilter(
      createResponse({
        pageEntities: [{ id: 'e1', label: 'Enterprise', score: 0.46, description: 'desc', source: 'backend' }],
      }),
      DEFAULT_SANITY_FILTER_CONFIG,
      {
        enabled: true,
        shape: 'list_like_coherent',
        capture: {
          kind: 'broad_hub',
          reason: 'many_links_low_body_density',
          confidence: 0.84,
          signals: {
            titleWordCount: 2,
            visibleTextLength: 1200,
            selectedTextLength: 0,
            headingCount: 6,
            linkCount: 40,
            textPerLinkRatio: 30,
            articleLength: 180,
            articleTextLength: 180,
            isProbablyReaderable: false,
            parseSucceeded: false,
          },
        },
      },
    );

    expect(result.suppressed).toBe(true);
    expect(result.reason).toBe('broad_hub_uncorroborated');
    expect(result.captureKind).toBe('broad_hub');
  });

  it('does not treat graph relations and search links as independent corroboration', () => {
    const result = applySanityFilter(
      createResponse({
        pageEntities: [{ id: 'e1', label: 'From', score: 0.68, description: 'desc', source: 'backend' }],
        graphRelations: [
          { id: 'rel-1', from: 'From', to: 'Linux', type: 'commonly_mentioned_with' },
        ],
        searchLinks: [
          { id: 'search:e1', title: 'Search From', url: 'https://example.com/search?q=From' },
        ],
      }),
      DEFAULT_SANITY_FILTER_CONFIG,
      {
        enabled: true,
        shape: 'list_like_coherent',
        capture: {
          kind: 'thin_capture',
          reason: 'fallback_low_confidence_capture',
          confidence: 0.55,
          signals: {
            titleWordCount: 2,
            visibleTextLength: 3872,
            selectedTextLength: 0,
            headingCount: 0,
            linkCount: 34,
            textPerLinkRatio: 113.88,
            articleLength: 3583,
            articleTextLength: 3583,
            isProbablyReaderable: false,
            parseSucceeded: true,
          },
        },
      },
    );

    expect(result.topEntityCorroborated).toBe(false);
    expect(result.corroboratedEntityCount).toBe(0);
    expect(result.supportingSurfaceCount).toBe(0);
    expect(result.suppressed).toBe(true);
    expect(result.reason).toBe('thin_capture_uncorroborated');
    expect(result.appliedMinTopEntityScore).toBe(0.75);
  });
});

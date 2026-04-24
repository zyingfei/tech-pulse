import { describe, expect, it } from 'vitest';
import type { BrowserAnnotationResponse } from '../../../src/shared/contracts/annotate';
import { groupAnalysisCards } from '../../../src/sidepanel/state/cardGrouping';

const createAnalysis = (): BrowserAnnotationResponse => ({
  headStatus: 'complete' as const,
  pageEntities: [
    { id: 'entity-1', label: 'React', score: 0.95, description: 'desc', source: 'backend' as const },
    { id: 'entity-2', label: 'Vite', score: 0.82, description: 'tooling', source: 'backend' as const },
    { id: 'entity-3', label: 'TypeScript', score: 0.78, description: 'language', source: 'backend' as const },
    { id: 'entity-4', label: 'GraphQL', score: 0.6, description: 'api', source: 'backend' as const },
  ],
  alternatives: [{ id: 'alt-1', title: 'Vite docs', summary: 'alt', url: 'https://vite.dev' }],
  graphRelations: [
    { id: 'graph-1', from: 'React', to: 'Vite', type: 'ecosystem' },
    { id: 'graph-2', from: 'Unmatched', to: 'GraphQL', type: 'related' },
  ],
  bridgeSuggestions: [{ id: 'bridge-1', title: 'TypeScript migration guide', reason: 'bridge', confidence: 0.7 }],
  memoryRecall: [{ id: 'memory-1', label: 'Prior React note', snippet: 'snippet' }],
  searchLinks: [
    { id: 'search:entity-1', title: 'Search React', url: 'https://google.com?q=react' },
    { id: 'search:missing', title: 'Search missing', url: 'https://google.com?q=missing' },
  ],
  recommendations: [],
  metadata: {
    requestId: 'req-123',
    generatedAt: '2026-04-22T12:00:00Z',
    surfaceScope: 'browser_sidepanel' as const,
    modelFamily: 'browser_ranker' as const,
    modelVersion: '2026.04.22',
    scorerFallback: false,
  },
});

describe('groupAnalysisCards', () => {
  it('attaches matching relations and search links to anchors, and leaves unmatched items in moreToExplore', () => {
    const analysis = createAnalysis();
    const grouped = groupAnalysisCards(analysis);

    expect(grouped.anchors.map((section) => section.anchorEntity.id)).toEqual([
      'entity-1',
      'entity-2',
      'entity-3',
    ]);
    expect(grouped.anchors[0]?.items.map((item) => item.id)).toEqual([
      'entity-1',
      'graph-1',
      'search:entity-1',
    ]);
    expect(grouped.moreToExplore.entities.map((item) => item.id)).toEqual(['entity-4']);
    expect(grouped.moreToExplore.graphRelations.map((item) => item.id)).toEqual(['graph-2']);
    expect(grouped.moreToExplore.searchLinks.map((item) => item.id)).toEqual(['search:missing']);
  });

  it('keeps alternatives and memory in moreToExplore when there are multiple anchors', () => {
    const grouped = groupAnalysisCards(createAnalysis());

    expect(grouped.moreToExplore.alternatives.map((item) => item.id)).toEqual(['alt-1']);
    expect(grouped.moreToExplore.memoryRecall.map((item) => item.id)).toEqual(['memory-1']);
  });

  it('attaches alternatives and memory to the single anchor when exactly one strong anchor exists', () => {
    const analysis = createAnalysis();
    analysis.pageEntities = [analysis.pageEntities[0]];

    const grouped = groupAnalysisCards(analysis);

    expect(grouped.anchors).toHaveLength(1);
    expect(grouped.anchors[0]?.items.map((item) => item.id)).toEqual([
      'entity-1',
      'graph-1',
      'search:entity-1',
      'alt-1',
      'memory-1',
    ]);
    expect(grouped.moreToExplore.alternatives).toEqual([]);
    expect(grouped.moreToExplore.memoryRecall).toEqual([]);
  });

  it('always leaves bridges in moreToExplore', () => {
    const grouped = groupAnalysisCards(createAnalysis());

    expect(grouped.moreToExplore.bridgeSuggestions.map((item) => item.id)).toEqual(['bridge-1']);
    expect(grouped.moreToExplore.bridgeSuggestions[0]?.category).toBe('bridgeSuggestions');
  });

  it('preserves requestId and original item references on grouped cards', () => {
    const analysis = createAnalysis();
    const grouped = groupAnalysisCards(analysis, {
      maxAnchors: 2,
      anchorScoreFloor: 0.5,
      groupedByDefault: false,
    });

    expect(grouped.anchors[0]?.anchorEntity.requestId).toBe('req-123');
    expect(grouped.anchors[0]?.anchorEntity.sourceItem).toBe(analysis.pageEntities[0]);
    expect(grouped.moreToExplore.entities[0]?.sourceItem).toBe(analysis.pageEntities[2]);
  });

  it('derives candidate sources from debug provenance when the summarized field is absent', () => {
    const analysis = createAnalysis();
    analysis.debug = {
      candidateProvenance: {
        'entity-1': [
          { kind: 'meili_title', score: 1, mentionCount: 1, distinctSentenceCount: 1 },
        ],
        'entity-2': [
          { kind: 'ac_heading', score: 1, mentionCount: 1, distinctSentenceCount: 1 },
          { kind: 'ac_heading', score: 0.8, mentionCount: 1, distinctSentenceCount: 1 },
        ],
      },
    };

    const grouped = groupAnalysisCards(analysis);

    expect(grouped.anchors[0]?.anchorEntity.candidateSources).toEqual(['meili_title']);
    expect(grouped.anchors[1]?.anchorEntity.candidateSources).toEqual(['ac_heading']);
  });
});

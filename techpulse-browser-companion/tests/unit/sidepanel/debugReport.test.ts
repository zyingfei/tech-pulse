import { describe, expect, it } from 'vitest';
import { buildDebugFilename, buildDebugReport } from '../../../src/sidepanel/state/debugReport';
import type { GroupedView, OverviewSection } from '../../../src/sidepanel/state/cardGrouping';
import type { BrowserAnnotationResponse } from '../../../src/shared/contracts/annotate';

const createAnalysis = (): BrowserAnnotationResponse => ({
  headStatus: 'complete',
  pageEntities: [{ id: 'e1', label: 'React', score: 0.9, description: 'desc', source: 'backend' }],
  alternatives: [],
  graphRelations: [{ id: 'g1', from: 'React', to: 'Vite', type: 'ecosystem' }],
  bridgeSuggestions: [],
  memoryRecall: [],
  searchLinks: [{ id: 'search:e1', title: 'Search React', url: 'https://google.com?q=react' }],
  recommendations: [],
  metadata: {
    requestId: 'req-123',
    generatedAt: '2026-04-23T00:00:00.000Z',
    surfaceScope: 'browser_sidepanel',
    modelFamily: 'browser_ranker',
    modelVersion: '2026.04.23',
    scorerFallback: false,
  },
});

const groupedView: GroupedView = {
  anchors: [
    {
      anchorEntity: {
        id: 'e1',
        title: 'React',
        label: 'Page Entity',
        category: 'pageEntities',
        requestId: 'req-123',
        description: 'desc',
        sourceItem: createAnalysis().pageEntities[0],
        actionUrl: 'https://google.com?q=react',
      },
      items: [],
    },
  ],
  moreToExplore: {
    entities: [],
    alternatives: [],
    bridgeSuggestions: [],
    graphRelations: [],
    searchLinks: [],
    memoryRecall: [],
  },
};

const overviewSections: OverviewSection[] = [
  { key: 'pageEntities', title: 'Page Entities', items: [] },
];

describe('debugReport', () => {
  it('builds stable debug filenames', () => {
    expect(buildDebugFilename('https://docs.github.com/en', '2026-04-23T04:00:00.000Z')).toBe(
      'techpulse-debug-docs.github.com-2026-04-23T04-00-00.000Z.json',
    );
  });

  it('builds a structured report for successful analysis', () => {
    const report = buildDebugReport({
      generatedAt: '2026-04-23T04:00:00.000Z',
      state: 'ready',
      pageUrl: 'https://docs.github.com/en',
      tabId: 7,
      blockedReason: null,
      error: '',
      identity: {
        visitorId: 'visitor-1',
        sessionId: 'session-1',
        tabSessionId: 'tab-session-1',
        requestId: 'req-123',
      },
      snapshot: {
        url: 'https://docs.github.com/en',
        canonicalUrl: 'https://docs.github.com/en',
        domain: 'docs.github.com',
        title: 'GitHub Docs',
        contentHash: 'hash-1',
        extractionMeta: {
          visibleTextLength: 1200,
          selectedTextLength: 0,
          headingsCollected: 6,
          linksCollected: 20,
          visibleTextTruncated: false,
          selectedTextTruncated: false,
          headingsTruncated: false,
          linksTruncated: false,
        },
        headingPreview: [{ level: 1, text: 'GitHub Docs' }],
        linkPreview: [{ href: 'https://docs.github.com/en/get-started', text: 'Get started' }],
        readabilityProbe: {
          isProbablyReaderable: false,
          articleLength: 160,
          articleTextLength: 160,
          parseSucceeded: false,
        },
        pageShape: null,
        capture: {
          kind: 'broad_hub',
          reason: 'many_links_low_body_density',
          confidence: 0.84,
          signals: {
            titleWordCount: 2,
            visibleTextLength: 1200,
            selectedTextLength: 0,
            headingCount: 6,
            linkCount: 20,
            textPerLinkRatio: 60,
            articleLength: 160,
            articleTextLength: 160,
            isProbablyReaderable: false,
            parseSucceeded: false,
          },
        },
      },
      diagnostics: {
        access: {
          urlVisible: true,
          policyAllowed: true,
          reason: null,
          details: null,
        },
        capture: {
          kind: 'broad_hub',
          reason: 'many_links_low_body_density',
          confidence: 0.84,
          signals: {
            titleWordCount: 2,
            visibleTextLength: 1200,
            selectedTextLength: 0,
            headingCount: 6,
            linkCount: 20,
            textPerLinkRatio: 60,
            articleLength: 160,
            articleTextLength: 160,
            isProbablyReaderable: false,
            parseSucceeded: false,
          },
        },
        pageShape: null,
        sanityFilter: {
          suppressed: false,
          reason: 'none',
          topEntityScore: 0.9,
          resultDiversity: 3,
          appliedMinTopEntityScore: 0.4,
          corroboratedEntityCount: 1,
          supportingSurfaceCount: 2,
          topEntityCorroborated: true,
          captureKind: 'broad_hub',
        },
      },
      analysis: createAnalysis(),
      activeTab: 'grouped',
      groupedView,
      overviewSections,
      events: [],
    });

    expect(report.backend?.counts.pageEntities).toBe(1);
    expect(report.rendered?.groupedAnchorTitles).toEqual(['React']);
    expect(report.snapshot?.capture?.kind).toBe('broad_hub');
  });
});

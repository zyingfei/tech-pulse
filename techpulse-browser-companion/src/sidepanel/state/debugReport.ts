import type { BrowserAnnotationResponse } from '../../shared/contracts/annotate';
import type {
  AnalysisDiagnostics,
  DebugReport,
  DebugTrailEntry,
  SnapshotDiagnosticsSummary,
} from '../../shared/contracts/debug';
import type { OverviewSection, GroupedView } from './cardGrouping';

const topN = <T>(items: T[], count: number): T[] => items.slice(0, count);

export const buildDebugFilename = (url: string | null, generatedAt: string): string => {
  const timestamp = generatedAt.replaceAll(':', '-');
  const hostname = (() => {
    if (!url) {
      return 'unknown-page';
    }
    try {
      return new URL(url).hostname.replace(/[^a-z0-9.-]+/gi, '-').toLowerCase();
    } catch {
      return 'unknown-page';
    }
  })();
  return `techpulse-debug-${hostname}-${timestamp}.json`;
};

export const buildDebugReport = (input: {
  generatedAt?: string;
  state: string;
  pageUrl: string | null;
  tabId: number | null;
  blockedReason: string | null;
  error: string | null;
  identity: {
    visitorId: string | null;
    sessionId: string | null;
    tabSessionId: string | null;
    requestId: string | null;
  };
  snapshot: SnapshotDiagnosticsSummary | null;
  diagnostics: AnalysisDiagnostics | null;
  analysis: BrowserAnnotationResponse | null;
  activeTab: 'grouped' | 'overview';
  groupedView: GroupedView | null;
  overviewSections: OverviewSection[];
  events: DebugTrailEntry[];
}): DebugReport => {
  const generatedAt = input.generatedAt ?? new Date().toISOString();
  const groupedAnchorTitles = input.groupedView?.anchors.map((section) => section.anchorEntity.title) ?? [];
  const moreToExploreCount = input.groupedView
    ? [
        input.groupedView.moreToExplore.entities.length,
        input.groupedView.moreToExplore.alternatives.length,
        input.groupedView.moreToExplore.bridgeSuggestions.length,
        input.groupedView.moreToExplore.graphRelations.length,
        input.groupedView.moreToExplore.searchLinks.length,
        input.groupedView.moreToExplore.memoryRecall.length,
      ].reduce((sum, value) => sum + value, 0)
    : 0;

  return {
    schemaVersion: '2026-04-23',
    generatedAt,
    state: input.state,
    page: {
      url: input.pageUrl,
      canonicalUrl: input.snapshot?.canonicalUrl ?? null,
      domain: input.snapshot?.domain ?? null,
      title: input.snapshot?.title ?? null,
      tabId: input.tabId,
    },
    identity: input.identity,
    snapshot: input.snapshot,
    diagnostics: input.diagnostics,
    backend: input.analysis
      ? (() => {
          const pageEntities = input.analysis.pageEntities ?? [];
          const alternatives = input.analysis.alternatives ?? [];
          const graphRelations = input.analysis.graphRelations ?? [];
          const bridgeSuggestions = input.analysis.bridgeSuggestions ?? [];
          const memoryRecall = input.analysis.memoryRecall ?? [];
          const searchLinks = input.analysis.searchLinks ?? [];
          const recommendations = input.analysis.recommendations ?? [];
          return {
            headStatus: input.analysis.headStatus,
            metadata: input.analysis.metadata ?? null,
            counts: {
              pageEntities: pageEntities.length,
              alternatives: alternatives.length,
              graphRelations: graphRelations.length,
              bridgeSuggestions: bridgeSuggestions.length,
              memoryRecall: memoryRecall.length,
              searchLinks: searchLinks.length,
              recommendations: recommendations.length,
            },
            topEntities: topN(pageEntities, 5).map((entity) => ({
              id: entity.id,
              label: entity.label,
              score: entity.score,
              description: entity.description,
            })),
            topRelations: topN(graphRelations, 5).map((relation) => ({
              id: relation.id,
              from: relation.from,
              to: relation.to,
              type: relation.type,
            })),
            topBridgeSuggestions: topN(bridgeSuggestions, 5).map((suggestion) => ({
              id: suggestion.id,
              title: suggestion.title,
              reason: suggestion.reason,
              confidence: suggestion.confidence,
            })),
            topSearchLinks: topN(searchLinks, 5).map((link) => ({
              id: link.id,
              title: link.title,
              url: link.url,
            })),
          };
        })()
      : null,
    rendered: input.groupedView
      ? {
          activeTab: input.activeTab,
          groupedAnchorCount: input.groupedView.anchors.length,
          groupedAnchorTitles,
          moreToExploreCount,
          overviewSectionCounts: input.overviewSections.map((section) => ({
            key: section.key,
            count: section.items.length,
          })),
        }
      : null,
    result: {
      blockedReason: input.blockedReason,
      error: input.error || null,
    },
    events: input.events,
  };
};

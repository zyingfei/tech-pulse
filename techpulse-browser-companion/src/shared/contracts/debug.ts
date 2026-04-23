import type { SnapshotExtractionMeta } from './annotate';
import type { BrowserAnnotationResponse } from './annotate';
import type { ReadabilityProbeResult } from '../../content/readabilityProbe';

export type CaptureKind = 'coherent_article' | 'broad_hub' | 'thin_capture' | 'selected_excerpt';

export interface CaptureDiagnostics {
  kind: CaptureKind;
  reason: string;
  confidence: number;
  signals: {
    titleWordCount: number;
    visibleTextLength: number;
    selectedTextLength: number;
    headingCount: number;
    linkCount: number;
    textPerLinkRatio: number;
    articleLength: number | null;
    articleTextLength: number | null;
    isProbablyReaderable: boolean;
    parseSucceeded: boolean;
  };
}

export interface HeadingPreview {
  level: number;
  text: string;
}

export interface LinkPreview {
  href: string;
  text: string | null;
}

export interface SnapshotDiagnosticsSummary {
  url: string;
  canonicalUrl: string;
  domain: string;
  title: string;
  contentHash: string;
  extractionMeta: SnapshotExtractionMeta;
  headingPreview: HeadingPreview[];
  linkPreview: LinkPreview[];
  readabilityProbe: ReadabilityProbeResult;
  pageShape: {
    shape: string;
    reason: string;
    signals: Record<string, unknown>;
  } | null;
  capture: CaptureDiagnostics | null;
}

export interface SanityFilterDiagnostics {
  suppressed: boolean;
  reason:
    | 'none'
    | 'weak_top_entity_uncorroborated'
    | 'broad_hub_uncorroborated'
    | 'thin_capture_uncorroborated';
  topEntityScore: number;
  resultDiversity: number;
  appliedMinTopEntityScore: number;
  corroboratedEntityCount: number;
  supportingSurfaceCount: number;
  topEntityCorroborated: boolean;
  captureKind: CaptureKind | null;
}

export interface AnalysisDiagnostics {
  access: {
    urlVisible: boolean;
    policyAllowed: boolean;
    reason: string | null;
    details: string | null;
  };
  capture: CaptureDiagnostics | null;
  pageShape: {
    shape: string;
    reason: string;
    signals: Record<string, unknown>;
  } | null;
  sanityFilter: SanityFilterDiagnostics | null;
}

export interface DebugTrailEntry {
  at: string;
  kind: 'stage' | 'event';
  label: string;
  data: Record<string, unknown>;
}

export interface DebugReport {
  schemaVersion: '2026-04-23';
  generatedAt: string;
  state: string;
  page: {
    url: string | null;
    canonicalUrl: string | null;
    domain: string | null;
    title: string | null;
    tabId: number | null;
  };
  identity: {
    visitorId: string | null;
    sessionId: string | null;
    tabSessionId: string | null;
    requestId: string | null;
  };
  snapshot: SnapshotDiagnosticsSummary | null;
  diagnostics: AnalysisDiagnostics | null;
  backend: {
    headStatus: BrowserAnnotationResponse['headStatus'] | null;
    metadata: BrowserAnnotationResponse['metadata'] | null;
    counts: {
      pageEntities: number;
      alternatives: number;
      graphRelations: number;
      bridgeSuggestions: number;
      memoryRecall: number;
      searchLinks: number;
      recommendations: number;
    };
    topEntities: Array<{
      id: string;
      label: string;
      score: number;
      description: string;
    }>;
    topRelations: Array<{
      id: string;
      from: string;
      to: string;
      type: string;
    }>;
    topBridgeSuggestions: Array<{
      id: string;
      title: string;
      reason: string;
      confidence: number;
    }>;
    topSearchLinks: Array<{
      id: string;
      title: string;
      url: string;
    }>;
  } | null;
  rendered: {
    activeTab: 'grouped' | 'overview';
    groupedAnchorCount: number;
    groupedAnchorTitles: string[];
    moreToExploreCount: number;
    overviewSectionCounts: Array<{
      key: string;
      count: number;
    }>;
  } | null;
  result: {
    blockedReason: string | null;
    error: string | null;
  };
  events: DebugTrailEntry[];
}

import type { BrowserHeadStatus } from './events';

export interface PageHeading {
  level: number;
  text: string;
}

export interface PageLink {
  href: string;
  text: string | null;
}

export interface SnapshotExtractionMeta {
  visibleTextLength: number;
  selectedTextLength: number;
  headingsCollected: number;
  linksCollected: number;
  visibleTextTruncated: boolean;
  selectedTextTruncated: boolean;
  headingsTruncated: boolean;
  linksTruncated: boolean;
}

export interface PageSnapshot {
  url: string;
  canonicalUrl: string;
  domain: string;
  title: string;
  visibleText: string;
  headings: PageHeading[];
  links: PageLink[];
  selectedText: string | null;
  contentHash: string;
  extractionMeta: SnapshotExtractionMeta;
}

export interface BackendAnnotationRequest {
  snapshot: PageSnapshot;
  visitorId: string;
  sessionId: string;
  tabSessionId: string;
}

export interface AnnotationEntity {
  id: string;
  label: string;
  score: number;
  description: string;
  source: 'backend';
}

export interface AnnotationAlternative {
  id: string;
  title: string;
  summary: string;
  url: string;
}

export interface AnnotationRelation {
  id: string;
  from: string;
  to: string;
  type: string;
}

export interface AnnotationBridgeSuggestion {
  id: string;
  title: string;
  reason: string;
  confidence: number;
}

export interface AnnotationMemoryRecall {
  id: string;
  label: string;
  snippet: string;
}

export interface AnnotationSearchLink {
  id: string;
  title: string;
  url: string;
}

export interface BrowserAnnotationMetadata {
  requestId: string;
  generatedAt: string;
  surfaceScope: 'browser_sidepanel';
  modelFamily: 'browser_ranker';
  modelVersion: string | null;
  scorerFallback: boolean;
}

export interface BrowserAnnotationRecommendation {
  entityId: string;
  canonicalName: string;
  score: number;
  reasonCodes: string[];
}

export interface SignalSource {
  kind: string;
  score: number;
  mentionCount: number;
  distinctSentenceCount: number;
}

export interface AnnotationDebug {
  candidateProvenance?: Record<string, SignalSource[]>;
  candidateSources?: Record<string, string[]>;
}

export interface BrowserAnnotationResponse {
  headStatus: BrowserHeadStatus | 'error';
  pageEntities: AnnotationEntity[];
  alternatives: AnnotationAlternative[];
  graphRelations: AnnotationRelation[];
  bridgeSuggestions: AnnotationBridgeSuggestion[];
  memoryRecall: AnnotationMemoryRecall[];
  searchLinks: AnnotationSearchLink[];
  recommendations: BrowserAnnotationRecommendation[];
  metadata: BrowserAnnotationMetadata;
  debug?: AnnotationDebug;
}

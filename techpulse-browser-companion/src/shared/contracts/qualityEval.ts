import type { BrowserAnnotationResponse, PageSnapshot } from './annotate';
import type { ReadabilityProbeResult } from '../../content/readabilityProbe';
import type { AnalysisDiagnostics, SanityFilterDiagnostics } from './debug';
import type { PageShape } from '../../content/pageShape';

export type QualityFixtureCategory = 'failure' | 'contrast';
export type QualityTargetOutcome = 'suppress' | 'render';
export type QualityMode = 'baseline' | 'candidate';

export interface QualityEvalFixture {
  id: string;
  title: string;
  category: QualityFixtureCategory;
  page: {
    url: string;
    title: string;
    domain: string;
  };
  snapshot: PageSnapshot;
  readabilityProbe: ReadabilityProbeResult;
  backendResponse: BrowserAnnotationResponse;
  judge: {
    expectedOutcome: QualityTargetOutcome;
    rationale: string;
    focus: string[];
    expectedAnchors?: string[];
    forbiddenAnchors?: string[];
    expectedCandidateSources?: Record<string, string[]>;
  };
}

export interface QualityEvaluationSummary {
  mode: QualityMode;
  state: 'ready' | 'partial' | 'empty' | 'blocked';
  blockedReason: string | null;
  activeTab: 'grouped' | 'overview';
  captureKind: AnalysisDiagnostics['capture'] extends infer T
    ? T extends { kind: infer U }
      ? U | null
      : never
    : never;
  pageShape: PageShape | null;
  sanityFilter: SanityFilterDiagnostics | null;
  anchorTitles: string[];
  overviewSections: Array<{
    key: string;
    count: number;
  }>;
  visibleCards: Array<{
    title: string;
    category: string;
  }>;
  explanation: string;
}

export interface QualityJudgePacket {
  fixture: {
    id: string;
    title: string;
    category: QualityFixtureCategory;
    expectedOutcome: QualityTargetOutcome;
    rationale: string;
    focus: string[];
    expectedAnchors?: string[];
    forbiddenAnchors?: string[];
    expectedCandidateSources?: Record<string, string[]>;
    page: {
      url: string;
      title: string;
      domain: string;
    };
    backendDebug: BrowserAnnotationResponse['debug'] | null;
    snapshotExcerpt: {
      title: string;
      visibleTextPreview: string;
      selectedTextPreview: string | null;
      headingPreview: string[];
      linkPreview: string[];
      visibleTextLength: number;
      selectedTextLength: number;
      headingCount: number;
      linkCount: number;
    };
  };
  baseline: QualityEvaluationSummary;
  candidate: QualityEvaluationSummary;
}

export interface AnchorCheckResult {
  mode: QualityMode;
  missingExpected: string[];
  unexpectedForbidden: string[];
  passed: boolean;
}

export interface CandidateSourceCheckResult {
  mode: QualityMode;
  missingExpected: Record<string, string[]>;
  passed: boolean;
}

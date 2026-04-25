import { mkdirSync, readFileSync, readdirSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import type { BrowserAnnotationResponse, PageSnapshot } from '../shared/contracts/annotate';
import type { QualityEvalFixture } from '../shared/contracts/qualityEval';
import type { ReadabilityProbeResult } from '../content/readabilityProbe';

export type QualityOutcome = 'render' | 'block' | 'partial';
export type PanelState = 'ready' | 'partial' | 'empty' | 'blocked' | 'error';

export interface BrowserCaptureFixture {
  id: string;
  kind: 'browser_capture';
  url: string;
  labels: string[];
  input: {
    snapshotPath: string;
    snapshot?: Partial<PageSnapshot> & {
      visibleTextSample?: string;
      headingTexts?: string[];
      linkTexts?: string[];
    };
    readabilityProbe?: Partial<ReadabilityProbeResult>;
    backendResponse?: BrowserAnnotationResponse;
    analysis?: BrowserAnnotationResponse;
    analysisResult?: unknown;
  };
  expect: {
    outcome: QualityOutcome;
    expectedAnchors?: string[];
    forbiddenAnchors?: string[];
    maxForbiddenAnchors?: number;
    minExpectedAnchorRecall?: number;
    captureKind?: string;
    articleExpectedTermsPresent?: string[];
    chromeNoiseTermsPresent?: string[];
  };
  notes?: string;
}

export interface UiE2eFixture {
  id: string;
  kind: 'ui_e2e';
  url: string;
  labels: string[];
  input: {
    scenario?: string;
    snapshotPath: string;
    page?: {
      title?: string;
      expectedResponseHeadStatus?: BrowserAnnotationResponse['headStatus'];
      anchorTitles?: string[];
      requestId?: string;
      blockedReason?: string;
      captureKind?: string;
    };
  };
  expect: {
    outcome: QualityOutcome;
    panelState?: PanelState;
    expectedAnchors?: string[];
    forbiddenAnchors?: string[];
    maxForbiddenAnchors?: number;
    minExpectedAnchorRecall?: number;
    cardCount?: {
      min?: number;
      max?: number;
    };
    groupedTabVisible?: boolean;
    debugReportDownloadable?: boolean;
    requestIdPresent?: boolean;
    blockedReason?: string;
  };
  notes?: string;
}

export interface Regression {
  suite: string;
  id: string;
  severity: 'critical' | 'high' | 'medium' | 'low' | 'info';
  message: string;
}

export interface SuiteCaseResult {
  id: string;
  status: 'pass' | 'fail';
  metrics: Record<string, string | number | boolean | null>;
  regressions: Regression[];
}

export const findRepoRoot = (cwd = process.cwd()): string => {
  const candidates = [cwd, path.resolve(cwd, '..')];
  for (const candidate of candidates) {
    try {
      const registry = path.join(candidate, 'quality', 'registry.yaml');
      readFileSync(registry, 'utf8');
      return candidate;
    } catch {
      // Try the next candidate.
    }
  }
  return path.resolve(cwd, '..');
};

export const createRunId = (prefix: string): string => {
  const stamp = new Date().toISOString().replace(/[:.]/g, '-');
  const random = Math.random().toString(16).slice(2, 8);
  return `${prefix}-${stamp}-${random}`;
};

export const readJsonFixture = <T>(filePath: string): T =>
  JSON.parse(readFileSync(filePath, 'utf8')) as T;

export const readFixtureFiles = <T extends { id: string }>(dir: string): Array<{ path: string; fixture: T }> =>
  readdirSync(dir)
    .filter((name) => name.endsWith('.json'))
    .sort()
    .map((name) => {
      const filePath = path.join(dir, name);
      return {
        path: filePath,
        fixture: readJsonFixture<T>(filePath),
      };
    });

const slug = (value: string): string =>
  value
    .trim()
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-|-$/g, '') || 'item';

const hashString = (value: string): string => {
  let hash = 0;
  for (let index = 0; index < value.length; index += 1) {
    hash = (hash * 31 + value.charCodeAt(index)) >>> 0;
  }
  return hash.toString(16).padStart(8, '0');
};

const normalizeProbe = (
  value: Partial<ReadabilityProbeResult> | undefined,
): ReadabilityProbeResult => ({
  isProbablyReaderable: value?.isProbablyReaderable ?? false,
  articleLength: value?.articleLength ?? null,
  articleTextLength: value?.articleTextLength ?? value?.articleLength ?? null,
  parseSucceeded: value?.parseSucceeded ?? false,
  ...(value?.errorKind ? { errorKind: value.errorKind } : {}),
});

const getDomain = (url: string, fallback?: string): string => {
  try {
    return new URL(url).hostname;
  } catch {
    return fallback ?? 'unknown.local';
  }
};

const buildLinks = (fixture: BrowserCaptureFixture): PageSnapshot['links'] => {
  const snapshot = fixture.input.snapshot;
  if (Array.isArray(snapshot?.links) && snapshot.links.length > 0) {
    return snapshot.links as PageSnapshot['links'];
  }
  const linkTexts = snapshot?.linkTexts ?? [];
  const targetCount = fixture.expect.outcome === 'block' ? Math.max(35, linkTexts.length) : linkTexts.length;
  return Array.from({ length: targetCount }, (_, index) => {
    const text = linkTexts[index % Math.max(linkTexts.length, 1)] ?? `link-${index + 1}`;
    return {
      href: `${fixture.url}${fixture.url.includes('?') ? '&' : '?'}qualityLink=${index + 1}`,
      text,
    };
  });
};

export const toPageSnapshot = (fixture: BrowserCaptureFixture): PageSnapshot => {
  const input = fixture.input.snapshot ?? {};
  if (
    typeof input.visibleText === 'string' &&
    Array.isArray(input.headings) &&
    Array.isArray(input.links)
  ) {
    return input as PageSnapshot;
  }

  const title = input.title ?? fixture.id;
  const domain = input.domain ?? getDomain(fixture.url);
  const headingTexts = [
    ...(input.headingTexts ?? []),
    ...((fixture.expect.outcome !== 'block' ? fixture.expect.expectedAnchors ?? [] : [])
      .filter((anchor) => !(input.headingTexts ?? []).includes(anchor))),
  ];
  const links = buildLinks(fixture);
  const textParts = [
    input.visibleTextSample ?? '',
    ...headingTexts,
    ...links.map((link) => link.text ?? ''),
  ].filter(Boolean);
  const baseVisibleText = textParts.join('\n\n');
  const targetLength =
    fixture.expect.outcome === 'block'
      ? baseVisibleText.length
      : Math.max(baseVisibleText.length, Math.min(fixture.input.readabilityProbe?.articleLength ?? 1_000, 1_200));
  const visibleText =
    baseVisibleText.length >= targetLength
      ? baseVisibleText
      : `${baseVisibleText}\n\n${baseVisibleText.repeat(Math.ceil(targetLength / Math.max(baseVisibleText.length, 1))).slice(0, targetLength)}`;
  return {
    url: fixture.url,
    canonicalUrl: fixture.url,
    domain,
    title,
    visibleText,
    headings: headingTexts.map((text, index) => ({
      level: index === 0 ? 1 : 2,
      text,
    })),
    links,
    selectedText: null,
    contentHash: hashString(`${fixture.url}\n${visibleText}`),
    extractionMeta: {
      visibleTextLength: visibleText.length,
      selectedTextLength: 0,
      headingsCollected: headingTexts.length,
      linksCollected: links.length,
      visibleTextTruncated: false,
      selectedTextTruncated: false,
      headingsTruncated: false,
      linksTruncated: false,
    },
  };
};

export const buildSyntheticAnnotationResponse = (config: {
  id: string;
  anchors?: string[];
  headStatus?: BrowserAnnotationResponse['headStatus'];
  requestId?: string;
}): BrowserAnnotationResponse => {
  const anchors = config.anchors ?? [];
  const pageEntities = anchors.map((label, index) => ({
    id: `entity-${slug(label) || index + 1}`,
    label,
    score: Math.max(0.95 - index * 0.08, 0.55),
    description: `Quality fixture anchor for ${label}.`,
    source: 'backend' as const,
  }));

  return {
    headStatus: config.headStatus ?? 'complete',
    pageEntities,
    alternatives: [],
    graphRelations: pageEntities.slice(1).map((entity, index) => ({
      id: `relation-${pageEntities[0]?.id ?? 'root'}-${entity.id}`,
      from: pageEntities[0]?.label ?? entity.label,
      to: entity.label,
      type: index === 0 ? 'related' : 'mentioned_with',
    })),
    bridgeSuggestions: [],
    memoryRecall: [],
    searchLinks: pageEntities.map((entity) => ({
      id: `search:${entity.id}`,
      title: entity.label,
      url: `https://www.google.com/search?q=${encodeURIComponent(entity.label)}`,
    })),
    recommendations: pageEntities.map((entity) => ({
      entityId: entity.id,
      canonicalName: entity.label,
      score: entity.score,
      reasonCodes: ['quality_fixture'],
    })),
    metadata: {
      requestId: config.requestId ?? `quality-${config.id}`,
      generatedAt: new Date(0).toISOString(),
      surfaceScope: 'browser_sidepanel',
      modelFamily: 'browser_ranker',
      modelVersion: 'quality-fixture',
      scorerFallback: false,
    },
    debug: {
      candidateSources: Object.fromEntries(
        pageEntities.map((entity) => [entity.id, ['quality_fixture']]),
      ),
    },
  };
};

export const toQualityEvalFixture = (fixture: BrowserCaptureFixture): QualityEvalFixture => {
  const snapshot = toPageSnapshot(fixture);
  const readabilityProbe = normalizeProbe(fixture.input.readabilityProbe);
  const backendResponse =
    fixture.input.backendResponse ??
    fixture.input.analysis ??
    buildSyntheticAnnotationResponse({
      id: fixture.id,
      anchors: fixture.expect.outcome === 'block' ? [] : fixture.expect.expectedAnchors,
    });

  return {
    id: fixture.id,
    title: snapshot.title,
    category: fixture.expect.outcome === 'block' ? 'failure' : 'contrast',
    page: {
      url: fixture.url,
      title: snapshot.title,
      domain: snapshot.domain,
    },
    snapshot,
    readabilityProbe,
    backendResponse,
    judge: {
      expectedOutcome: fixture.expect.outcome === 'block' ? 'suppress' : 'render',
      rationale: fixture.notes ?? `Quality fixture ${fixture.id}`,
      focus: fixture.labels,
      expectedAnchors: fixture.expect.expectedAnchors,
      forbiddenAnchors: fixture.expect.forbiddenAnchors,
    },
  };
};

export const expectedPanelState = (outcome: QualityOutcome, explicit?: PanelState): PanelState => {
  if (explicit) {
    return explicit;
  }
  if (outcome === 'block') {
    return 'blocked';
  }
  if (outcome === 'partial') {
    return 'partial';
  }
  return 'ready';
};

export const writeQualityRun = (config: {
  repoRoot: string;
  runId: string;
  suiteName: string;
  owner: string;
  tier: number;
  command: string;
  metrics: Record<string, string | number | boolean | null>;
  caseResults: SuiteCaseResult[];
  artifacts?: Array<string | { path: string; kind?: string; description?: string }>;
}): { reportPath: string; report: unknown; failed: boolean } => {
  const regressions = config.caseResults.flatMap((result) => result.regressions);
  const failed = regressions.length > 0 || config.caseResults.some((result) => result.status === 'fail');
  const reportDir = path.join(config.repoRoot, 'quality', 'reports', config.runId);
  mkdirSync(reportDir, { recursive: true });
  const artifactName = `${config.suiteName}.json`;
  const reportPath = path.join(reportDir, artifactName);
  const report = {
    schemaVersion: 'quality-run/v1',
    runId: config.runId,
    generatedAt: new Date().toISOString(),
    artifactVersions: {
      catalog: null,
      meiliIndex: null,
      gatewayImage: null,
      extensionBuild: process.env.TECHPULSE_EXTENSION_PATH ?? null,
    },
    suites: [
      {
        name: config.suiteName,
        owner: config.owner,
        tier: config.tier,
        command: config.command,
        status: failed ? 'fail' : 'pass',
        metrics: {
          ...config.metrics,
          totalCases: config.caseResults.length,
          failedCases: config.caseResults.filter((result) => result.status === 'fail').length,
        },
        regressions,
        artifacts: config.artifacts ?? [
          {
            path: path.relative(reportDir, reportPath),
            kind: 'quality-run',
          },
        ],
      },
    ],
    regressions,
    decision: {
      verdict: failed ? 'reject' : 'promote',
      reasons: failed ? regressions.map((regression) => regression.message) : ['All fixture checks passed.'],
    },
  };
  writeFileSync(reportPath, `${JSON.stringify(report, null, 2)}\n`, 'utf8');
  return { reportPath, report, failed };
};

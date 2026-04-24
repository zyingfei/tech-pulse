import type { BrowserAnnotationResponse } from '../shared/contracts/annotate';
import {
  DEFAULT_BROWSER_CONFIG,
  type BrowserConfig,
} from '../shared/contracts/config';
import type {
  AnchorCheckResult,
  CandidateSourceCheckResult,
  QualityEvalFixture,
  QualityEvaluationSummary,
  QualityJudgePacket,
  QualityMode,
} from '../shared/contracts/qualityEval';
import { evaluateCaptureDiagnostics } from '../content/captureDiagnostics';
import { classifyPageShape, type PageShapeResult } from '../content/pageShape';
import { buildOverviewSections, flattenGroupedCards, groupAnalysisCards } from '../sidepanel/state/cardGrouping';
import { applySanityFilter } from '../sidepanel/state/sanityFilter';

const VISIBLE_CARD_LIMIT = 8;

const mapHeadStatus = (
  status: BrowserAnnotationResponse['headStatus'],
): 'ready' | 'partial' | 'empty' => {
  if (status === 'empty') {
    return 'empty';
  }
  if (status === 'partial') {
    return 'partial';
  }
  return 'ready';
};

const getTopEntityScore = (response: BrowserAnnotationResponse): number =>
  response.pageEntities.reduce((maxScore, entity) => Math.max(maxScore, entity.score), 0);

const getResultDiversity = (response: BrowserAnnotationResponse): number =>
  [
    response.pageEntities,
    response.alternatives,
    response.graphRelations,
    response.bridgeSuggestions,
    response.memoryRecall,
    response.searchLinks,
  ].filter((items) => items.length > 0).length;

const evaluateBaselinePageShape = (
  fixture: QualityEvalFixture,
  config: BrowserConfig,
): PageShapeResult => {
  const linkCount = fixture.snapshot.links.length;
  const textPerLinkRatio =
    linkCount > 0
      ? fixture.snapshot.visibleText.trim().length / linkCount
      : Number.POSITIVE_INFINITY;
  const hasSelection = Boolean(fixture.snapshot.selectedText?.trim());
  const articleLength = fixture.readabilityProbe.articleLength;

  if (hasSelection) {
    return {
      shape: 'article_like',
      reason: 'selected_text_override',
      signals: {
        isProbablyReaderable: fixture.readabilityProbe.isProbablyReaderable,
        articleLength,
        linkCount,
        headingCount: fixture.snapshot.headings.length,
        titleWordCount: fixture.snapshot.title.trim().split(/\s+/).filter(Boolean).length,
        textPerLinkRatio,
        hasSelection,
        parseSucceeded: fixture.readabilityProbe.parseSucceeded,
      },
    };
  }

  if (
    fixture.readabilityProbe.isProbablyReaderable &&
    fixture.readabilityProbe.parseSucceeded &&
    (articleLength ?? 0) >= config.pageShape.articleLengthMin
  ) {
    return classifyPageShape({
      snapshot: fixture.snapshot,
      readabilityProbe: fixture.readabilityProbe,
    }, config.pageShape);
  }

  if (
    fixture.readabilityProbe.isProbablyReaderable &&
    fixture.readabilityProbe.parseSucceeded &&
    (articleLength ?? 0) >= config.pageShape.articleLengthCoherent
  ) {
    return {
      shape: 'list_like_coherent',
      reason: 'readable_short_article',
      signals: {
        isProbablyReaderable: fixture.readabilityProbe.isProbablyReaderable,
        articleLength,
        linkCount,
        headingCount: fixture.snapshot.headings.length,
        titleWordCount: fixture.snapshot.title.trim().split(/\s+/).filter(Boolean).length,
        textPerLinkRatio,
        hasSelection,
        parseSucceeded: fixture.readabilityProbe.parseSucceeded,
      },
    };
  }

  if (
    !fixture.readabilityProbe.isProbablyReaderable &&
    linkCount >= config.pageShape.minLinksForIndex &&
    textPerLinkRatio < config.pageShape.maxTextPerLinkRatio
  ) {
    return {
      shape: 'multi_topic_index',
      reason: 'not_readable_many_links',
      signals: {
        isProbablyReaderable: fixture.readabilityProbe.isProbablyReaderable,
        articleLength,
        linkCount,
        headingCount: fixture.snapshot.headings.length,
        titleWordCount: fixture.snapshot.title.trim().split(/\s+/).filter(Boolean).length,
        textPerLinkRatio,
        hasSelection,
        parseSucceeded: fixture.readabilityProbe.parseSucceeded,
      },
    };
  }

  if (!fixture.readabilityProbe.parseSucceeded || !fixture.readabilityProbe.isProbablyReaderable) {
    return {
      shape: 'list_like_coherent',
      reason: 'inconclusive_soft_allow',
      signals: {
        isProbablyReaderable: fixture.readabilityProbe.isProbablyReaderable,
        articleLength,
        linkCount,
        headingCount: fixture.snapshot.headings.length,
        titleWordCount: fixture.snapshot.title.trim().split(/\s+/).filter(Boolean).length,
        textPerLinkRatio,
        hasSelection,
        parseSucceeded: fixture.readabilityProbe.parseSucceeded,
      },
    };
  }

  return {
    shape: 'article_like',
    reason: 'default_article_like',
    signals: {
      isProbablyReaderable: fixture.readabilityProbe.isProbablyReaderable,
      articleLength,
      linkCount,
      headingCount: fixture.snapshot.headings.length,
      titleWordCount: fixture.snapshot.title.trim().split(/\s+/).filter(Boolean).length,
      textPerLinkRatio,
      hasSelection,
      parseSucceeded: fixture.readabilityProbe.parseSucceeded,
    },
  };
};

const summarizeVisibleCards = (
  mode: QualityMode,
  response: BrowserAnnotationResponse,
  config: BrowserConfig,
) => {
  const overviewSections = buildOverviewSections(response);
  if (mode === 'baseline') {
    return {
      activeTab: 'overview' as const,
      anchorTitles: [] as string[],
      overviewSections,
      visibleCards: overviewSections
        .flatMap((section) =>
          section.items.map((item) => ({
            title: item.title,
            category: item.category,
          })),
        )
        .slice(0, VISIBLE_CARD_LIMIT),
    };
  }

  const groupedView = groupAnalysisCards(response, config.grouping);
  const activeTab: 'grouped' | 'overview' =
    groupedView.anchors.length > 0 ? 'grouped' : 'overview';
  const groupedCards =
    activeTab === 'grouped'
      ? flattenGroupedCards(groupedView)
      : overviewSections.flatMap((section) => section.items);

  return {
    activeTab,
    anchorTitles: groupedView.anchors.map((section) => section.anchorEntity.title),
    overviewSections,
    visibleCards: groupedCards
      .map((item) => ({
        title: item.title,
        category: item.category,
      }))
      .slice(0, VISIBLE_CARD_LIMIT),
  };
};

const evaluateBaseline = (
  fixture: QualityEvalFixture,
  config: BrowserConfig,
): QualityEvaluationSummary => {
  const capture = evaluateCaptureDiagnostics(fixture.snapshot, fixture.readabilityProbe);
  const pageShape = evaluateBaselinePageShape(fixture, config);

  const topEntityScore = getTopEntityScore(fixture.backendResponse);
  const resultDiversity = getResultDiversity(fixture.backendResponse);
  const weakResults =
    topEntityScore < config.sanityFilter.minTopEntityScore &&
    resultDiversity < config.sanityFilter.minResultDiversity;

  if (pageShape.shape === 'multi_topic_index') {
    return {
      mode: 'baseline',
      state: 'blocked',
      blockedReason: 'page_shape_index',
      activeTab: 'overview',
      captureKind: capture.kind,
      pageShape: pageShape.shape,
      sanityFilter: null,
      anchorTitles: [],
      overviewSections: [],
      visibleCards: [],
      explanation: 'Baseline blocks only clear multi-topic index pages.',
    };
  }

  if (weakResults) {
    return {
      mode: 'baseline',
      state: 'blocked',
      blockedReason: 'weak_results',
      activeTab: 'overview',
      captureKind: capture.kind,
      pageShape: pageShape.shape,
      sanityFilter: null,
      anchorTitles: [],
      overviewSections: [],
      visibleCards: [],
      explanation: 'Baseline suppressed because top-entity score and diversity were both too low.',
    };
  }

  const summary = summarizeVisibleCards('baseline', fixture.backendResponse, config);
  return {
    mode: 'baseline',
    state: mapHeadStatus(fixture.backendResponse.headStatus),
    blockedReason: null,
    activeTab: summary.activeTab,
    captureKind: capture.kind,
    pageShape: pageShape.shape,
    sanityFilter: null,
    anchorTitles: summary.anchorTitles,
    overviewSections: summary.overviewSections.map((section) => ({
      key: section.key,
      count: section.items.length,
    })),
    visibleCards: summary.visibleCards,
    explanation: 'Baseline shows the flat overview unless the simple weak-results check trips.',
  };
};

const evaluateCandidate = (
  fixture: QualityEvalFixture,
  config: BrowserConfig,
): QualityEvaluationSummary => {
  const capture = evaluateCaptureDiagnostics(fixture.snapshot, fixture.readabilityProbe);
  const pageShape = classifyPageShape({
    snapshot: fixture.snapshot,
    readabilityProbe: fixture.readabilityProbe,
  }, config.pageShape);

  if (config.features.pageShapeGuard && pageShape.shape === 'multi_topic_index') {
    return {
      mode: 'candidate',
      state: 'blocked',
      blockedReason: 'page_shape_index',
      activeTab: 'overview',
      captureKind: capture.kind,
      pageShape: pageShape.shape,
      sanityFilter: null,
      anchorTitles: [],
      overviewSections: [],
      visibleCards: [],
      explanation: 'Candidate blocks the page before rendering because it looks like a multi-topic index.',
    };
  }

  const sanityFilter = applySanityFilter(fixture.backendResponse, config.sanityFilter, {
    enabled: config.features.sanityFilter,
    shape: pageShape.shape,
    capture,
  });

  if (sanityFilter.suppressed) {
    return {
      mode: 'candidate',
      state: 'blocked',
      blockedReason: 'weak_results',
      activeTab: 'overview',
      captureKind: capture.kind,
      pageShape: pageShape.shape,
      sanityFilter,
      anchorTitles: [],
      overviewSections: [],
      visibleCards: [],
      explanation: `Candidate suppressed the results because ${sanityFilter.reason}.`,
    };
  }

  const summary = summarizeVisibleCards('candidate', fixture.backendResponse, config);
  return {
    mode: 'candidate',
    state: mapHeadStatus(fixture.backendResponse.headStatus),
    blockedReason: null,
    activeTab: summary.activeTab,
    captureKind: capture.kind,
    pageShape: pageShape.shape,
    sanityFilter,
    anchorTitles: summary.anchorTitles,
    overviewSections: summary.overviewSections.map((section) => ({
      key: section.key,
      count: section.items.length,
    })),
    visibleCards: summary.visibleCards,
    explanation:
      summary.activeTab === 'grouped'
        ? 'Candidate defaults to the clustered map because anchor entities were found.'
        : 'Candidate falls back to details because no confident clusters were available.',
  };
};

export const evaluateQualityFixture = (
  fixture: QualityEvalFixture,
  mode: QualityMode,
  config: BrowserConfig = DEFAULT_BROWSER_CONFIG,
): QualityEvaluationSummary =>
  mode === 'baseline'
    ? evaluateBaseline(fixture, config)
    : evaluateCandidate(fixture, config);

const previewText = (value: string | null | undefined, maxLength = 280): string | null => {
  const normalized = value?.replace(/\s+/g, ' ').trim();
  if (!normalized) {
    return null;
  }
  return normalized.length <= maxLength ? normalized : `${normalized.slice(0, maxLength)}…`;
};

const normalizeAnchor = (value: string): string => value.trim().toLowerCase();

const normalizeCandidateKind = (value: string): string => value.trim().toLowerCase();

const resolveEntityCandidateSources = (
  response: BrowserAnnotationResponse,
  entityId: string,
): string[] => {
  const directSources = response.debug?.candidateSources?.[entityId] ?? [];
  if (directSources.length > 0) {
    return [...new Set(directSources.map((kind) => kind.trim()).filter(Boolean))];
  }
  return [
    ...new Set(
      (response.debug?.candidateProvenance?.[entityId] ?? [])
        .map((signalSource) => signalSource.kind.trim())
        .filter(Boolean),
    ),
  ];
};

export const checkAnchors = (
  summary: QualityEvaluationSummary,
  fixture: QualityEvalFixture,
): AnchorCheckResult => {
  const expected = (fixture.judge.expectedAnchors ?? []).map(normalizeAnchor);
  const forbidden = (fixture.judge.forbiddenAnchors ?? []).map(normalizeAnchor);
  const visible = summary.visibleCards.map((card) => normalizeAnchor(card.title));
  const visibleSet = new Set(visible);
  const missingExpected = expected.filter((title) => !visibleSet.has(title));
  const unexpectedForbidden = forbidden.filter((title) => visibleSet.has(title));
  return {
    mode: summary.mode,
    missingExpected,
    unexpectedForbidden,
    passed: missingExpected.length === 0 && unexpectedForbidden.length === 0,
  };
};

export const checkCandidateSources = (
  summary: QualityEvaluationSummary,
  fixture: QualityEvalFixture,
): CandidateSourceCheckResult => {
  const expectations = fixture.judge.expectedCandidateSources ?? {};
  const entityByTitle = new Map(
    fixture.backendResponse.pageEntities.map((entity) => [normalizeAnchor(entity.label), entity] as const),
  );
  const missingExpected: Record<string, string[]> = {};

  for (const [entityTitle, expectedKinds] of Object.entries(expectations)) {
    const entity = entityByTitle.get(normalizeAnchor(entityTitle));
    const actualKinds = new Set(
      (entity ? resolveEntityCandidateSources(fixture.backendResponse, entity.id) : []).map(
        normalizeCandidateKind,
      ),
    );
    const missingKinds = (expectedKinds ?? [])
      .map((kind) => kind.trim())
      .filter(Boolean)
      .filter((kind) => !actualKinds.has(normalizeCandidateKind(kind)));
    if (missingKinds.length > 0) {
      missingExpected[entityTitle] = missingKinds;
    }
  }

  return {
    mode: summary.mode,
    missingExpected,
    passed: Object.keys(missingExpected).length === 0,
  };
};

export const buildQualityJudgePacket = (
  fixture: QualityEvalFixture,
  config: BrowserConfig = DEFAULT_BROWSER_CONFIG,
): QualityJudgePacket => ({
  fixture: {
    id: fixture.id,
    title: fixture.title,
    category: fixture.category,
    expectedOutcome: fixture.judge.expectedOutcome,
    rationale: fixture.judge.rationale,
    focus: fixture.judge.focus,
    expectedAnchors: fixture.judge.expectedAnchors,
    forbiddenAnchors: fixture.judge.forbiddenAnchors,
    expectedCandidateSources: fixture.judge.expectedCandidateSources,
    page: fixture.page,
    backendDebug: fixture.backendResponse.debug ?? null,
    snapshotExcerpt: {
      title: fixture.snapshot.title,
      visibleTextPreview: previewText(fixture.snapshot.visibleText) ?? '',
      selectedTextPreview: previewText(fixture.snapshot.selectedText),
      headingPreview: fixture.snapshot.headings.slice(0, 6).map((heading) => heading.text),
      linkPreview: fixture.snapshot.links
        .slice(0, 6)
        .map((link) => link.text?.trim() || link.href),
      visibleTextLength: fixture.snapshot.visibleText.trim().length,
      selectedTextLength: fixture.snapshot.selectedText?.trim().length ?? 0,
      headingCount: fixture.snapshot.headings.length,
      linkCount: fixture.snapshot.links.length,
    },
  },
  baseline: evaluateQualityFixture(fixture, 'baseline', config),
  candidate: evaluateQualityFixture(fixture, 'candidate', config),
});

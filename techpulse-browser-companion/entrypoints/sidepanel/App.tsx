import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { BrowserAnnotationResponse } from '../../src/shared/contracts/annotate';
import type { BrowserEventType } from '../../src/shared/contracts/events';
import type {
  AnalysisDiagnostics,
  DebugTrailEntry,
  SnapshotDiagnosticsSummary,
} from '../../src/shared/contracts/debug';
import { CardSection } from '../../src/sidepanel/components/CardSection';
import type {
  GroupedCard,
  GroupedView,
  OverviewSection,
} from '../../src/sidepanel/state/cardGrouping';
import {
  buildOverviewSections,
  flattenGroupedCards,
  groupAnalysisCards,
} from '../../src/sidepanel/state/cardGrouping';
import {
  buildDebugFilename,
  buildDebugReport,
} from '../../src/sidepanel/state/debugReport';
import { AuthNeededCard } from '../../src/sidepanel/components/AuthNeededCard';
import type {
  BlockedReason,
  PanelEventContext,
  PanelTab,
  SidePanelState,
} from '../../src/sidepanel/state/panelState';
import {
  isResultState,
  mapCardClickEvent,
  mapCardImpressionEvent,
  mapEventRequestId,
} from '../../src/sidepanel/state/panelState';
import { sendRuntimeMessageWithTimeout } from '../../src/shared/utils/runtimeMessaging';

interface AnalyzeResult {
  status: 'ok' | 'blocked' | 'error';
  uiStatus?: SidePanelState;
  reason?: string;
  blockedReason?: BlockedReason;
  data?: BrowserAnnotationResponse;
  tabId?: number;
  tabSessionId?: string;
  config?: {
    features: {
      groupedTab: boolean;
    };
    grouping: {
      maxAnchors: number;
      anchorScoreFloor: number;
      groupedByDefault: boolean;
    };
  };
  snapshot?: SnapshotDiagnosticsSummary;
  diagnostics?: AnalysisDiagnostics;
  authRequired?: boolean;
  signInUrl?: string;
}

interface SessionContext {
  status: 'ok';
  identity: {
    visitorId: string;
    sessionId: string;
  };
}

const REQUESTABLE_PAGE_ORIGINS = ['http://*/*', 'https://*/*'];
const PAGE_ACCESS_MISSING_PREFIX = 'pageAccessMissing:';
const EMPTY_ANALYSIS_RESPONSE: BrowserAnnotationResponse = {
  headStatus: 'empty',
  pageEntities: [],
  alternatives: [],
  graphRelations: [],
  bridgeSuggestions: [],
  memoryRecall: [],
  searchLinks: [],
  recommendations: [],
  metadata: {
    requestId: '',
    generatedAt: '',
    surfaceScope: 'browser_sidepanel',
    modelFamily: 'browser_ranker',
    modelVersion: null,
    scorerFallback: false,
  },
};

const removeById = <T extends { id: string }>(items: T[], itemId: string): T[] =>
  items.filter((item) => item.id !== itemId);

const createEventId = () =>
  typeof crypto.randomUUID === 'function'
    ? crypto.randomUUID()
    : `${Date.now()}-${Math.random()}`;

const getAnnotationRequestId = (response: BrowserAnnotationResponse): string | null => {
  const metadata = (response as { metadata?: { requestId?: unknown } }).metadata;
  return typeof metadata?.requestId === 'string' ? metadata.requestId : null;
};

const appendTrail = (
  setDebugTrail: React.Dispatch<React.SetStateAction<DebugTrailEntry[]>>,
  entry: DebugTrailEntry,
) => {
  setDebugTrail((current) => [...current.slice(-39), entry]);
};

const createStageTrailEntry = (label: string, data: Record<string, unknown>): DebugTrailEntry => ({
  at: new Date().toISOString(),
  kind: 'stage',
  label,
  data,
});

const summarizeStateCopy = (
  state: SidePanelState,
  blockedReason: BlockedReason | null,
  diagnostics: AnalysisDiagnostics | null,
): string => {
  if (state === 'partial') {
    return 'Partial results returned. Showing the strongest verified clusters.';
  }
  if (state === 'empty') {
    return 'No strong matches survived the quality checks for this page.';
  }
  if (state === 'blocked' && blockedReason === 'page_shape_index') {
    return 'This page looks more like an index or feed than a single technical article.';
  }
  if (state === 'blocked' && blockedReason === 'weak_results') {
    return diagnostics?.capture?.kind === 'thin_capture'
      ? 'The capture looked too thin to trust these results yet.'
      : 'The returned results were too weak or weakly corroborated to show confidently.';
  }
  if (state === 'blocked') {
    return 'Analysis stopped before extraction because the page did not meet policy or permission requirements.';
  }
  if (state === 'error') {
    return 'The analysis request did not complete successfully.';
  }
  if (state === 'loading') {
    return 'Collecting page structure, validating quality, and preparing the knowledge map.';
  }
  if (state === 'ready') {
    return 'Analysis complete. Review the map first, then use Details if you need the evidence trail.';
  }
  return 'Open the side panel on a technical page to build a knowledge map of what it covers.';
};

const downloadJsonReport = async (filename: string, body: unknown) => {
  const blob = new Blob([JSON.stringify(body, null, 2)], { type: 'application/json' });
  const url = URL.createObjectURL(blob);
  try {
    await chrome.downloads.download({
      url,
      filename,
      saveAs: false,
      conflictAction: 'uniquify',
    });
  } finally {
    setTimeout(() => URL.revokeObjectURL(url), 1_000);
  }
};

export default function App() {
  const [state, setState] = useState<SidePanelState>('idle');
  const [analysis, setAnalysis] = useState<BrowserAnnotationResponse>(EMPTY_ANALYSIS_RESPONSE);
  const [analysisSnapshot, setAnalysisSnapshot] = useState<SnapshotDiagnosticsSummary | null>(null);
  const [analysisDiagnostics, setAnalysisDiagnostics] = useState<AnalysisDiagnostics | null>(null);
  const [debugTrail, setDebugTrail] = useState<DebugTrailEntry[]>([]);
  const [analyzedTabId, setAnalyzedTabId] = useState<number | null>(null);
  const [tabSessionId, setTabSessionId] = useState<string | null>(null);
  const [pageUrl, setPageUrl] = useState<string | null>(null);
  const [requestId, setRequestId] = useState<string | null>(null);
  const [error, setError] = useState<string>('');
  const [blockedReason, setBlockedReason] = useState<BlockedReason | null>(null);
  const [activeTab, setActiveTab] = useState<PanelTab>('overview');
  const [groupedTabEnabled, setGroupedTabEnabled] = useState(true);
  const [groupingConfig, setGroupingConfig] = useState({
    maxAnchors: 3,
    anchorScoreFloor: 0.5,
    groupedByDefault: false,
  });
  const [debugVisible, setDebugVisible] = useState(false);
  const [identity, setIdentity] = useState({ visitorId: '', sessionId: '' });
  const [attemptTimestamp, setAttemptTimestamp] = useState<string | null>(null);
  const [authPrompt, setAuthPrompt] = useState<{ signInUrl: string } | null>(null);
  const missingRequestIdWarnedRef = useRef(false);
  const authRetryAttemptedRef = useRef(false);

  const eventContext = (tabId: number | null | undefined = analyzedTabId): PanelEventContext => ({
    tabSessionId,
    tabId: tabId ?? analyzedTabId,
    pageUrl,
    visitorId: identity.visitorId,
    sessionId: identity.sessionId,
    requestId,
  });

  const resetAnalysis = useCallback((nextState: SidePanelState, nextError = '') => {
    setState(nextState);
    setAnalysis(EMPTY_ANALYSIS_RESPONSE);
    setAnalyzedTabId(null);
    setTabSessionId(null);
    setPageUrl(null);
    setRequestId(null);
    setBlockedReason(null);
    setGroupedTabEnabled(true);
    setError(nextError);
  }, []);

  const applyAnalyzeResponse = useCallback(
    (response: AnalyzeResult) => {
      setAnalysisSnapshot(response.snapshot ?? null);
      setAnalysisDiagnostics(response.diagnostics ?? null);
      appendTrail(
        setDebugTrail,
        createStageTrailEntry(`analysis_${response.status}`, {
          state: response.uiStatus ?? response.status,
          blockedReason: response.blockedReason ?? null,
          reason: response.reason ?? null,
          captureKind: response.diagnostics?.capture?.kind ?? null,
          pageShape: response.diagnostics?.pageShape?.shape ?? null,
          sanityReason: response.diagnostics?.sanityFilter?.reason ?? null,
        }),
      );

      if (response.status === 'ok' && response.data) {
        const nextRequestId = getAnnotationRequestId(response.data);
        const nextGroupingConfig = response.config?.grouping ?? {
          maxAnchors: 3,
          anchorScoreFloor: 0.5,
          groupedByDefault: false,
        };
        const nextGroupedView = groupAnalysisCards(response.data, nextGroupingConfig);
        if (nextRequestId === null && !missingRequestIdWarnedRef.current) {
          console.warn('annotate response missing metadata.requestId — update gateway');
          missingRequestIdWarnedRef.current = true;
        }
        setState(response.uiStatus ?? 'ready');
        setAnalysis(response.data);
        setAnalyzedTabId(response.tabId ?? null);
        setTabSessionId(response.tabSessionId ?? null);
        setPageUrl(response.snapshot?.url ?? null);
        setRequestId(nextRequestId);
        setGroupedTabEnabled(response.config?.features.groupedTab ?? true);
        setGroupingConfig(nextGroupingConfig);
        setActiveTab(
          (response.config?.features.groupedTab ?? true) && nextGroupedView.anchors.length > 0
            ? 'grouped'
            : 'overview',
        );
        setBlockedReason(null);
        setError('');
        setAuthPrompt(null);
        authRetryAttemptedRef.current = false;
        return;
      }

      setState(response.status === 'blocked' ? 'blocked' : 'error');
      setAnalysis(EMPTY_ANALYSIS_RESPONSE);
      setAnalyzedTabId(response.tabId ?? null);
      setTabSessionId(response.tabSessionId ?? null);
      setPageUrl(response.snapshot?.url ?? null);
      setRequestId(null);
      setBlockedReason(response.blockedReason ?? null);
      setError(response.reason ?? '');
      if (response.authRequired) {
        setAuthPrompt({ signInUrl: response.signInUrl ?? 'https://alpha.techpulse.example' });
      } else {
        setAuthPrompt(null);
      }
    },
    [],
  );

  const trackEvent = useCallback(
    async (
      type: BrowserEventType,
      payload: Record<string, unknown>,
      options?: { tabId?: number | null; requestId?: string | null },
    ) => {
      const context = eventContext(options?.tabId ?? null);
      const event = {
        eventId: createEventId(),
        type,
        occurredAt: new Date().toISOString(),
        visitorId: context.visitorId,
        sessionId: context.sessionId,
        tabSessionId: context.tabSessionId,
        tabId: context.tabId,
        pageUrl: context.pageUrl,
        payload,
        requestId: mapEventRequestId(type, {
          requestId: options?.requestId ?? context.requestId,
        }),
      };
      await sendRuntimeMessageWithTimeout({ type: 'TRACK_EVENT', event });
      appendTrail(setDebugTrail, {
        at: new Date().toISOString(),
        kind: 'event',
        label: type,
        data: {
          ...payload,
          tabId: event.tabId ?? null,
          requestId: event.requestId ?? null,
        },
      });
    },
    [analyzedTabId, identity, tabSessionId, pageUrl, requestId],
  );

  const analyzeCurrentPage = useCallback(async (options?: { resetAuthRetry?: boolean }) => {
    if (options?.resetAuthRetry !== false) {
      authRetryAttemptedRef.current = false;
    }
    const startedAt = new Date().toISOString();
    setAttemptTimestamp(startedAt);
    setDebugTrail([
      createStageTrailEntry('analysis_requested', {
        pageUrl,
        analyzedTabId,
      }),
    ]);
    setState('loading');
    setError('');
    setBlockedReason(null);
    setAuthPrompt(null);
    try {
      const response = (await sendRuntimeMessageWithTimeout({
        type: 'ANALYZE_ACTIVE_PAGE',
      })) as AnalyzeResult;
      applyAnalyzeResponse(response);
    } catch (error_) {
      const message = error_ instanceof Error ? error_.message : 'Analysis request failed';
      setAnalysisSnapshot(null);
      setAnalysisDiagnostics(null);
      setBlockedReason(null);
      setAuthPrompt(null);
      resetAnalysis('error', message);
      appendTrail(
        setDebugTrail,
        createStageTrailEntry('analysis_error', {
          reason: message,
        }),
      );
    }
  }, [analyzedTabId, applyAnalyzeResponse, pageUrl, resetAnalysis]);

  useEffect(() => {
    const retryAfterSignIn = () => {
      if (!authPrompt || authRetryAttemptedRef.current || document.visibilityState !== 'visible') {
        return;
      }
      authRetryAttemptedRef.current = true;
      void analyzeCurrentPage({ resetAuthRetry: false });
    };

    document.addEventListener('visibilitychange', retryAfterSignIn);
    return () => {
      document.removeEventListener('visibilitychange', retryAfterSignIn);
    };
  }, [analyzeCurrentPage, authPrompt]);

  const requestPageAccessAndRetry = useCallback(async () => {
    setState('loading');
    setError('');
    try {
      const granted = await chrome.permissions.request({ origins: REQUESTABLE_PAGE_ORIGINS });
      appendTrail(
        setDebugTrail,
        createStageTrailEntry('page_access_request', {
          granted,
        }),
      );
      if (!granted) {
        setState('blocked');
        setError('Chrome permission request was dismissed.');
        return;
      }
      await analyzeCurrentPage();
    } catch (error_) {
      resetAnalysis(
        'error',
        error_ instanceof Error ? error_.message : 'Permission request failed',
      );
    }
  }, [analyzeCurrentPage, resetAnalysis]);

  const dismissCard = useCallback(
    async (card: Pick<GroupedCard, 'category' | 'id' | 'requestId'>) => {
      await trackEvent(
        'dismiss_card',
        { cardId: card.id, source: card.category },
        { requestId: card.requestId },
      );
      setAnalysis((current) => {
        if (card.category === 'pageEntities') {
          return { ...current, pageEntities: removeById(current.pageEntities, card.id) };
        }
        if (card.category === 'alternatives') {
          return { ...current, alternatives: removeById(current.alternatives, card.id) };
        }
        if (card.category === 'graphRelations') {
          return { ...current, graphRelations: removeById(current.graphRelations, card.id) };
        }
        if (card.category === 'bridgeSuggestions') {
          return { ...current, bridgeSuggestions: removeById(current.bridgeSuggestions, card.id) };
        }
        if (card.category === 'memoryRecall') {
          return { ...current, memoryRecall: removeById(current.memoryRecall, card.id) };
        }
        return { ...current, searchLinks: removeById(current.searchLinks, card.id) };
      });
    },
    [trackEvent],
  );

  const clickCard = useCallback(
    async (card: GroupedCard) => {
      await trackEvent(
        mapCardClickEvent(card.category),
        { cardId: card.id, source: card.category, tab: activeTab },
        { requestId: card.requestId },
      );
      if (card.actionUrl) {
        window.open(card.actionUrl, '_blank', 'noopener,noreferrer');
      }
    },
    [activeTab, trackEvent],
  );

  const sendImpression = useCallback(
    async (card: Pick<GroupedCard, 'category' | 'id' | 'requestId'>) => {
      const type = mapCardImpressionEvent(card.category);
      if (!type) {
        return;
      }
      await trackEvent(
        type,
        { cardId: card.id, source: card.category, tab: activeTab },
        { requestId: card.requestId },
      );
    },
    [activeTab, trackEvent],
  );

  useEffect(() => {
    if (!isResultState(state)) {
      return;
    }
    const timeouts = [
      setTimeout(() => {
        void trackEvent('page_dwell_10s', { seconds: 10 });
      }, 10_000),
      setTimeout(() => {
        void trackEvent('page_dwell_30s', { seconds: 30 });
      }, 30_000),
      setTimeout(() => {
        void trackEvent('page_dwell_60s', { seconds: 60 });
      }, 60_000),
    ];
    return () => {
      for (const timeout of timeouts) {
        clearTimeout(timeout);
      }
    };
  }, [state, trackEvent]);

  useEffect(() => {
    if (!isResultState(state)) {
      return;
    }
    const overviewCards = buildOverviewSections(analysis).flatMap((section) => section.items);
    const groupedView = groupAnalysisCards(analysis, {
      maxAnchors: groupingConfig.maxAnchors,
      anchorScoreFloor: groupingConfig.anchorScoreFloor,
      groupedByDefault: groupingConfig.groupedByDefault,
    });
    const visibleCards =
      !groupedTabEnabled || activeTab === 'overview' || groupedView.anchors.length === 0
        ? overviewCards
        : flattenGroupedCards(groupedView);
    void Promise.all(visibleCards.map((item) => sendImpression(item)));
  }, [
    activeTab,
    analysis,
    groupedTabEnabled,
    groupingConfig.anchorScoreFloor,
    groupingConfig.maxAnchors,
    sendImpression,
    state,
  ]);

  useEffect(() => {
    const envDebug = (import.meta.env.WXT_PUBLIC_TECHPULSE_BROWSER_DEBUG ?? '').toString().toLowerCase();
    const buildTimeDebug = envDebug === '1' || envDebug === 'true';

    void chrome.storage.local
      .get({ techpulse_debug: null })
      .then(async (result) => {
        const stored = result.techpulse_debug ?? null;
        const initialDebug = typeof stored === 'boolean' ? stored : buildTimeDebug;

        if (stored === null && buildTimeDebug) {
          await chrome.storage.local.set({ techpulse_debug: true });
        }

        setDebugVisible(initialDebug);
      });
  }, []);

  useEffect(() => {
    void sendRuntimeMessageWithTimeout({ type: 'GET_SESSION_CONTEXT' })
      .then((response: unknown) => {
        const payload = response as SessionContext;
        if (payload?.status === 'ok') {
          setIdentity(payload.identity);
        }
      })
      .catch(() => undefined);
  }, []);

  const groupedCards = useMemo(
    () =>
      groupAnalysisCards(analysis, {
        maxAnchors: groupingConfig.maxAnchors,
        anchorScoreFloor: groupingConfig.anchorScoreFloor,
        groupedByDefault: groupingConfig.groupedByDefault,
      }),
    [analysis, groupingConfig.anchorScoreFloor, groupingConfig.groupedByDefault, groupingConfig.maxAnchors],
  );
  const overviewSections = useMemo(() => buildOverviewSections(analysis), [analysis]);
  const moreToExploreItems = useMemo(
    () => flattenGroupedCards({
      anchors: [],
      moreToExplore: groupedCards.moreToExplore,
    }),
    [groupedCards],
  );

  const canInteract = isResultState(state);
  const hasAttempt = attemptTimestamp !== null || state !== 'idle';
  const canRequestPageAccess =
    state === 'blocked' && error.startsWith(PAGE_ACCESS_MISSING_PREFIX);
  const hasMap = groupedTabEnabled && groupedCards.anchors.length > 0 && canInteract;
  const stateCopy = summarizeStateCopy(state, blockedReason, analysisDiagnostics);
  const extractionMeta = analysisSnapshot?.extractionMeta ?? {
    visibleTextLength: 0,
    selectedTextLength: 0,
    headingsCollected: 0,
    linksCollected: 0,
    visibleTextTruncated: false,
    selectedTextTruncated: false,
    headingsTruncated: false,
    linksTruncated: false,
  };
  const headingPreview = analysisSnapshot?.headingPreview ?? [];
  const linkPreview = analysisSnapshot?.linkPreview ?? [];

  const downloadDebugReportForCurrentState = useCallback(async () => {
    const report = buildDebugReport({
      generatedAt: new Date().toISOString(),
      state,
      pageUrl,
      tabId: analyzedTabId,
      blockedReason,
      error,
      identity: {
        visitorId: identity.visitorId || null,
        sessionId: identity.sessionId || null,
        tabSessionId,
        requestId,
      },
      snapshot: analysisSnapshot,
      diagnostics: analysisDiagnostics,
      analysis: isResultState(state) ? analysis : null,
      activeTab,
      groupedView: canInteract ? groupedCards : null,
      overviewSections: canInteract ? overviewSections : [],
      events: debugTrail,
    });
    const filename = buildDebugFilename(pageUrl ?? analysisSnapshot?.url ?? null, report.generatedAt);
    await downloadJsonReport(filename, report);
    appendTrail(
      setDebugTrail,
      createStageTrailEntry('debug_report_downloaded', {
        filename,
      }),
    );
  }, [
    activeTab,
    analysis,
    analysisDiagnostics,
    analysisSnapshot,
    analyzedTabId,
    blockedReason,
    canInteract,
    debugTrail,
    error,
    groupedCards,
    identity.sessionId,
    identity.visitorId,
    overviewSections,
    pageUrl,
    requestId,
    state,
    tabSessionId,
  ]);

  const switchTab = useCallback((nextTab: PanelTab) => {
    if (nextTab === activeTab) {
      return;
    }
    setActiveTab(nextTab);
    void trackEvent(nextTab === 'grouped' ? 'grouped_tab_viewed' : 'overview_tab_viewed', {});
  }, [activeTab, trackEvent]);

  return (
    <div className="panelShell">
      <section className="hero">
        <div className="heroCopy">
          <p className="eyebrow">{analysisSnapshot?.domain ?? 'Knowledge Map'}</p>
          <h1>TechPulse Browser Companion</h1>
          <p className="heroText">{stateCopy}</p>
        </div>
        <div className="heroActions">
          <span className={`statePill state-${state}`}>State: {state}</span>
          <div className="actionRow">
            <button
              className="button"
              disabled={state === 'loading'}
              onClick={() => void analyzeCurrentPage()}
              type="button"
            >
              {state === 'loading' ? 'Analyzing…' : 'Analyze this page'}
            </button>
            <button
              className="button buttonSecondary"
              disabled={!hasAttempt}
              onClick={() => {
                downloadDebugReportForCurrentState().catch((err) => {
                  console.error('[techpulse] downloadDebugReport failed', err);
                });
              }}
              type="button"
            >
              Download Debug Report
            </button>
            {canRequestPageAccess ? (
              <button className="button buttonSecondary" onClick={requestPageAccessAndRetry} type="button">
                Grant page access
              </button>
            ) : null}
          </div>
        </div>
      </section>

      <section className="statusPanel">
        <div className="statusSummary">
          <strong>{analysisSnapshot?.title ?? 'Waiting for analysis'}</strong>
          <p className="muted">{analysisSnapshot?.canonicalUrl ?? pageUrl ?? 'No page analyzed yet.'}</p>
        </div>
        {(state === 'error' || (state === 'blocked' && blockedReason !== 'page_shape_index' && blockedReason !== 'weak_results')) && (
          <p>{error}</p>
        )}
        {state === 'blocked' && blockedReason === 'page_shape_index' ? (
          <p>This page looks like a link index rather than a single technical article. Select a focused passage and retry if needed.</p>
        ) : null}
        {state === 'blocked' && blockedReason === 'weak_results' ? (
          <p>
            Results were suppressed because the evidence was too weak to present confidently.
            {analysisDiagnostics?.sanityFilter?.reason !== 'none'
              ? ` (${analysisDiagnostics?.sanityFilter?.reason})`
              : ''}
          </p>
        ) : null}
        <AuthNeededCard signInUrl={authPrompt?.signInUrl ?? null} />
      </section>

      {(hasMap || hasAttempt) && (
        <section className="tabBar">
          <button
            className={`tabButton ${activeTab === 'grouped' ? 'tabButtonActive' : ''}`}
            disabled={!hasMap}
            onClick={() => switchTab('grouped')}
            type="button"
          >
            Map
          </button>
          <button
            className={`tabButton ${activeTab === 'overview' ? 'tabButtonActive' : ''}`}
            disabled={!hasAttempt}
            onClick={() => switchTab('overview')}
            type="button"
          >
            Details
          </button>
        </section>
      )}

      {activeTab === 'grouped' && hasMap ? (
        <section className="mapGrid">
          {groupedCards.anchors.map((section) => (
            <div key={section.anchorEntity.id} className="cluster">
              <div className="clusterHeader">
                <span className="clusterBadge">Anchor</span>
                <h2>{section.anchorEntity.title}</h2>
              </div>
              <CardSection
                title="Cluster"
                variant="map"
                items={section.items}
                debugVisible={debugVisible}
                onClick={(item) => void clickCard(item as GroupedCard)}
                onDismiss={(id) => {
                  const card = section.items.find((item) => item.id === id);
                  if (card) {
                    void dismissCard(card);
                  }
                }}
                disabled={!canInteract}
              />
            </div>
          ))}
          {moreToExploreItems.length > 0 ? (
            <div className="cluster clusterMuted">
              <div className="clusterHeader">
                <span className="clusterBadge">Shared</span>
                <h2>More to explore</h2>
              </div>
              <CardSection
                title="Shared cluster"
                variant="map"
                items={moreToExploreItems}
                debugVisible={debugVisible}
                onClick={(item) => void clickCard(item as GroupedCard)}
                onDismiss={(id) => {
                  const card = moreToExploreItems.find((item) => item.id === id);
                  if (card) {
                    void dismissCard(card);
                  }
                }}
                disabled={!canInteract}
              />
            </div>
          ) : null}
        </section>
      ) : null}

      {(activeTab === 'overview' || !hasMap) && hasAttempt ? (
        <section className="detailsGrid">
          <article className="detailCard">
            <h2>Capture</h2>
            {analysisSnapshot ? (
              <>
                <p className="detailMetric">
                  <strong>{analysisDiagnostics?.capture?.kind ?? 'unknown'}</strong>
                  <span>{analysisDiagnostics?.capture?.reason ?? 'No capture diagnostics available.'}</span>
                </p>
                <div className="detailFacts">
                  <span>Visible text: {extractionMeta.visibleTextLength}</span>
                  <span>Headings: {extractionMeta.headingsCollected}</span>
                  <span>Links: {extractionMeta.linksCollected}</span>
                  <span>
                    Readerable: {analysisSnapshot.readabilityProbe.isProbablyReaderable ? 'yes' : 'no'}
                  </span>
                </div>
                {headingPreview.length > 0 ? (
                  <div className="detailList">
                    <strong>Top headings</strong>
                    <ul>
                      {headingPreview.map((heading) => (
                        <li key={`${heading.level}-${heading.text}`}>{heading.text}</li>
                      ))}
                    </ul>
                  </div>
                ) : null}
                {linkPreview.length > 0 ? (
                  <div className="detailList">
                    <strong>Sample links</strong>
                    <ul>
                      {linkPreview.slice(0, 5).map((link) => (
                        <li key={link.href}>{link.text || link.href}</li>
                      ))}
                    </ul>
                  </div>
                ) : null}
              </>
            ) : (
              <p className="muted">No capture diagnostics yet.</p>
            )}
          </article>

          <article className="detailCard">
            <h2>Decision trail</h2>
            {analysisDiagnostics ? (
              <>
                <p className="detailMetric">
                  <strong>Access</strong>
                  <span>
                    {analysisDiagnostics.access.policyAllowed ? 'Allowed' : 'Blocked'}
                    {analysisDiagnostics.access.reason ? ` · ${analysisDiagnostics.access.reason}` : ''}
                  </span>
                </p>
                {analysisDiagnostics.pageShape ? (
                  <p className="detailMetric">
                    <strong>Page shape</strong>
                    <span>
                      {analysisDiagnostics.pageShape.shape} · {analysisDiagnostics.pageShape.reason}
                    </span>
                  </p>
                ) : null}
                {analysisDiagnostics.sanityFilter ? (
                  <p className="detailMetric">
                    <strong>Quality gate</strong>
                    <span>
                      {analysisDiagnostics.sanityFilter.suppressed ? 'Suppressed' : 'Passed'} ·{' '}
                      {analysisDiagnostics.sanityFilter.reason}
                    </span>
                  </p>
                ) : null}
              </>
            ) : (
              <p className="muted">No decision diagnostics recorded yet.</p>
            )}
          </article>

          {canInteract ? (
            <article className="detailCard detailCardWide">
              <h2>Raw result surfaces</h2>
              {overviewSections.length > 0 ? (
                overviewSections.map((section) => (
                  <CardSection
                    key={section.key}
                    title={section.title}
                    variant="details"
                    items={section.items}
                    debugVisible={debugVisible}
                    onClick={(item) => void clickCard(item as GroupedCard)}
                    onDismiss={(id) => {
                      const card = section.items.find((item) => item.id === id);
                      if (card) {
                        void dismissCard(card);
                      }
                    }}
                    disabled={!canInteract}
                  />
                ))
              ) : (
                <p className="muted">No result cards were rendered for this attempt.</p>
              )}
            </article>
          ) : null}
        </section>
      ) : null}

      <p className={`muted ${debugVisible ? '' : 'hidden'}`} aria-hidden={!debugVisible}>
        Debug identity: visitor {identity.visitorId || 'uninitialized'} | session{' '}
        {identity.sessionId || 'uninitialized'}.
      </p>
    </div>
  );
}

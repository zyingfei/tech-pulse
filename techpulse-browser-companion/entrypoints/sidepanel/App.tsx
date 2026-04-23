import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { BrowserAnnotationResponse } from '../../src/shared/contracts/annotate';
import type { BrowserEventType } from '../../src/shared/contracts/events';
import type { ReadabilityProbeResult } from '../../src/content/readabilityProbe';
import { CardSection } from '../../src/sidepanel/components/CardSection';
import type { GroupedCard } from '../../src/sidepanel/state/cardGrouping';
import {
  buildOverviewSections,
  flattenGroupedCards,
  groupAnalysisCards,
} from '../../src/sidepanel/state/cardGrouping';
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
  snapshot?: {
    url: string;
    readabilityProbe?: ReadabilityProbeResult;
    pageShape?: string | null;
  };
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

export default function App() {
  const [state, setState] = useState<SidePanelState>('idle');
  const [analysis, setAnalysis] = useState<BrowserAnnotationResponse>(EMPTY_ANALYSIS_RESPONSE);
  const [analyzedTabId, setAnalyzedTabId] = useState<number | null>(null);
  const [tabSessionId, setTabSessionId] = useState<string | null>(null);
  const [pageUrl, setPageUrl] = useState<string | null>(null);
  const [requestId, setRequestId] = useState<string | null>(null);
  const [readabilityProbeResult, setReadabilityProbeResult] = useState<ReadabilityProbeResult | null>(null);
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
  const missingRequestIdWarnedRef = useRef(false);
  const previousTabSessionIdRef = useRef<string | null>(null);

  const eventContext = (tabId: number | null | undefined = analyzedTabId): PanelEventContext => ({
    tabSessionId,
    tabId: tabId ?? analyzedTabId,
    pageUrl,
    visitorId: identity.visitorId,
    sessionId: identity.sessionId,
    requestId,
  });

  const resetAnalysis = useCallback((nextState: 'blocked' | 'error', nextError: string) => {
    setState(nextState);
    setAnalysis(EMPTY_ANALYSIS_RESPONSE);
    setAnalyzedTabId(null);
    setTabSessionId(null);
    setPageUrl(null);
    setRequestId(null);
    setReadabilityProbeResult(null);
    setBlockedReason(null);
    setGroupedTabEnabled(true);
    setError(nextError);
  }, []);

  const applyAnalyzeResponse = useCallback(
    (response: AnalyzeResult) => {
      if (response.status === 'ok' && response.data) {
        const nextRequestId = getAnnotationRequestId(response.data);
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
        setReadabilityProbeResult(response.snapshot?.readabilityProbe ?? null);
        setGroupedTabEnabled(response.config?.features.groupedTab ?? true);
        setGroupingConfig(
          response.config?.grouping ?? {
            maxAnchors: 3,
            anchorScoreFloor: 0.5,
            groupedByDefault: false,
          },
        );
        setBlockedReason(null);
        return;
      }

      if (response.status === 'blocked') {
        resetAnalysis('blocked', response.reason ?? 'Blocked');
        setBlockedReason(response.blockedReason ?? 'policy');
        return;
      }

      resetAnalysis('error', response.reason ?? 'Unknown analysis error');
    },
    [resetAnalysis],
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
    },
    [analyzedTabId, identity, tabSessionId, pageUrl, requestId],
  );

  const analyzeCurrentPage = useCallback(async () => {
    setState('loading');
    setError('');
    try {
      const response = (await sendRuntimeMessageWithTimeout({
        type: 'ANALYZE_ACTIVE_PAGE',
      })) as AnalyzeResult;
      applyAnalyzeResponse(response);
    } catch (error_) {
      resetAnalysis(
        'error',
        error_ instanceof Error ? error_.message : 'Analysis request failed',
      );
    }
  }, [applyAnalyzeResponse, resetAnalysis]);

  const requestPageAccessAndRetry = useCallback(async () => {
    setState('loading');
    setError('');
    try {
      const granted = await chrome.permissions.request({ origins: REQUESTABLE_PAGE_ORIGINS });
      if (!granted) {
        resetAnalysis('blocked', 'Chrome permission request was dismissed.');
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
    void chrome.storage.local.get('techpulse_debug').then((result: { techpulse_debug?: unknown }) => {
      setDebugVisible(Boolean(result.techpulse_debug));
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

  useEffect(() => {
    if (tabSessionId && tabSessionId !== previousTabSessionIdRef.current) {
      previousTabSessionIdRef.current = tabSessionId;
      setActiveTab(groupingConfig.groupedByDefault && groupedTabEnabled ? 'grouped' : 'overview');
    }
  }, [groupedTabEnabled, groupingConfig.groupedByDefault, tabSessionId]);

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
  const canRequestPageAccess =
    state === 'blocked' && error.startsWith(PAGE_ACCESS_MISSING_PREFIX);
  const switchTab = useCallback((nextTab: PanelTab) => {
    if (nextTab === activeTab) {
      return;
    }
    setActiveTab(nextTab);
    void trackEvent(nextTab === 'grouped' ? 'grouped_tab_viewed' : 'overview_tab_viewed', {});
  }, [activeTab, trackEvent]);

  return (
    <div className="panel">
      <h1>TechPulse Browser Companion</h1>
      <section className="status">
        <p className="muted">
          State: <strong>{state}</strong>
        </p>
        {(state === 'idle' || state === 'loading') && (
          <button className="button" disabled={state === 'loading'} onClick={analyzeCurrentPage} type="button">
            Analyze this page
          </button>
        )}
        {canRequestPageAccess && (
          <button className="button" onClick={requestPageAccessAndRetry} type="button">
            Grant page access
          </button>
          )}
        {state === 'error' || (state === 'blocked' && blockedReason !== 'page_shape_index') ? (
          <p>{error}</p>
        ) : null}
      </section>
      {(state === 'ready' || state === 'partial' || state === 'empty') && (
        <section className="status">
          <p className={state === 'partial' ? 'muted' : ''}>
            {state === 'partial'
              ? 'Partial results returned. Showing top items.'
              : state === 'empty'
                ? 'No strong matches found. Showing best-effort recommendations.'
                : 'Analysis complete.'}
          </p>
        </section>
      )}
      {state === 'blocked' && blockedReason === 'page_shape_index' ? (
        <section className="status">
          <p>This page looks like a link index rather than a single technical article.</p>
          <button className="button" onClick={analyzeCurrentPage} type="button">
            Select text and re-analyze
          </button>
        </section>
      ) : null}
      {state === 'blocked' && blockedReason === 'policy' ? (
        <p className="muted">Page blocked by policy before extraction.</p>
      ) : null}
      {canInteract && (
        <section>
          {groupedTabEnabled ? (
            <div className="row" style={{ marginBottom: '0.75rem' }}>
              <button
                className="button"
                disabled={activeTab === 'grouped'}
                onClick={() => switchTab('grouped')}
                type="button"
              >
                Grouped
              </button>
              <button
                className="button"
                disabled={activeTab === 'overview'}
                onClick={() => switchTab('overview')}
                type="button"
              >
                Overview
              </button>
            </div>
          ) : null}
          {groupedTabEnabled && activeTab === 'grouped' ? (
            <>
              {groupedCards.anchors.length === 0 ? (
                <p className="muted">Grouped view is unavailable for this result set. Showing overview cards.</p>
              ) : null}
              {(groupedCards.anchors.length === 0 ? overviewSections : []).map((section) => (
                <CardSection
                  key={`overview-fallback-${section.key}`}
                  title={section.title}
                  items={section.items}
                  onClick={(item) => void clickCard(item as GroupedCard)}
                  onDismiss={(id) => {
                    const card = section.items.find((item) => item.id === id);
                    if (card) {
                      void dismissCard(card);
                    }
                  }}
                  disabled={!canInteract}
                />
              ))}
              {groupedCards.anchors.map((section) => (
                <CardSection
                  key={section.anchorEntity.id}
                  title={section.anchorEntity.title}
                  items={section.items}
                  onClick={(item) => void clickCard(item as GroupedCard)}
                  onDismiss={(id) => {
                    const card = section.items.find((item) => item.id === id);
                    if (card) {
                      void dismissCard(card);
                    }
                  }}
                  disabled={!canInteract}
                />
              ))}
              {moreToExploreItems.length > 0 ? (
                <CardSection
                  title="More To Explore"
                  items={moreToExploreItems}
                  onClick={(item) => void clickCard(item as GroupedCard)}
                  onDismiss={(id) => {
                    const card = moreToExploreItems.find((item) => item.id === id);
                    if (card) {
                      void dismissCard(card);
                    }
                  }}
                  disabled={!canInteract}
                />
              ) : null}
            </>
          ) : (
            overviewSections.map((section) => (
              <CardSection
                key={section.key}
                title={section.title}
                items={section.items}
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
          )}
        </section>
      )}
      <p className={`muted ${debugVisible ? '' : 'hidden'}`} aria-hidden={!debugVisible}>
        Debug: visitor {identity.visitorId || 'uninitialized'} | session {identity.sessionId || 'uninitialized'}.
      </p>
    </div>
  );
}

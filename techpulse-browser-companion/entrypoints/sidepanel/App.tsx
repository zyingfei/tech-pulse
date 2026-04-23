import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { BrowserAnnotationResponse } from '../../src/shared/contracts/annotate';
import type { BrowserEventType } from '../../src/shared/contracts/events';
import {
  CardSection,
  type CardItem,
} from '../../src/sidepanel/components/CardSection';
import type {
  CardCategory,
  PanelEventContext,
  SidePanelState,
} from '../../src/sidepanel/state/panelState';
import {
  isResultState,
  mapCardClickEvent,
  mapCardImpressionEvent,
  mapEventRequestId,
} from '../../src/sidepanel/state/panelState';
import { toSearchUrl } from '../../src/shared/deeplinks/search';
import { sendRuntimeMessageWithTimeout } from '../../src/shared/utils/runtimeMessaging';

interface AnalyzeResult {
  status: 'ok' | 'blocked' | 'error';
  uiStatus?: SidePanelState;
  reason?: string;
  data?: BrowserAnnotationResponse;
  tabId?: number;
  tabSessionId?: string;
  snapshot?: {
    url: string;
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

const safeArray = <T,>(value: T[] | undefined): T[] => value ?? [];

const removeById = <T extends { id: string }>(items: T[], itemId: string): T[] =>
  items.filter((item) => item.id !== itemId);

const createEventId = () =>
  typeof crypto.randomUUID === 'function'
    ? crypto.randomUUID()
    : `${Date.now()}-${Math.random()}`;

const toDefaultActionUrl = (query: string | null | undefined): string | undefined => {
  const normalizedQuery = query?.trim();
  if (!normalizedQuery) {
    return undefined;
  }
  return toSearchUrl({ provider: 'google', query: normalizedQuery });
};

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
  const [error, setError] = useState<string>('');
  const [debugVisible, setDebugVisible] = useState(false);
  const [identity, setIdentity] = useState({ visitorId: '', sessionId: '' });
  const missingRequestIdWarnedRef = useRef(false);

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
        return;
      }

      if (response.status === 'blocked') {
        resetAnalysis('blocked', response.reason ?? 'Blocked');
        return;
      }

      resetAnalysis('error', response.reason ?? 'Unknown analysis error');
    },
    [resetAnalysis],
  );

  const trackEvent = useCallback(
    async (type: BrowserEventType, payload: Record<string, unknown>, tabId?: number | null) => {
      const context = eventContext(tabId ?? null);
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
        requestId: mapEventRequestId(type, context),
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
    async (category: CardCategory, id: string) => {
      await trackEvent('dismiss_card', { cardId: id, source: category });
      setAnalysis((current) => {
        if (category === 'pageEntities') {
          return { ...current, pageEntities: removeById(current.pageEntities, id) };
        }
        if (category === 'alternatives') {
          return { ...current, alternatives: removeById(current.alternatives, id) };
        }
        if (category === 'graphRelations') {
          return { ...current, graphRelations: removeById(current.graphRelations, id) };
        }
        if (category === 'bridgeSuggestions') {
          return { ...current, bridgeSuggestions: removeById(current.bridgeSuggestions, id) };
        }
        if (category === 'memoryRecall') {
          return { ...current, memoryRecall: removeById(current.memoryRecall, id) };
        }
        return { ...current, searchLinks: removeById(current.searchLinks, id) };
      });
    },
    [trackEvent],
  );

  const clickCard = useCallback(
    async (category: CardCategory, item: CardItem) => {
      await trackEvent(mapCardClickEvent(category), { cardId: item.id, source: category });
      if (item.actionUrl) {
        window.open(item.actionUrl, '_blank', 'noopener,noreferrer');
      }
    },
    [trackEvent],
  );

  const sendImpression = useCallback(
    async (category: CardCategory, id: string) => {
      const type = mapCardImpressionEvent(category);
      if (!type) {
        return;
      }
      await trackEvent(type, { cardId: id, source: category });
    },
    [trackEvent],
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
    void Promise.all([
      ...safeArray(analysis.pageEntities).map((item) => sendImpression('pageEntities', item.id)),
      ...safeArray(analysis.alternatives).map((item) => sendImpression('alternatives', item.id)),
      ...safeArray(analysis.graphRelations).map((item) => sendImpression('graphRelations', item.id)),
      ...safeArray(analysis.bridgeSuggestions).map((item) => sendImpression('bridgeSuggestions', item.id)),
      ...safeArray(analysis.memoryRecall).map((item) => sendImpression('memoryRecall', item.id)),
    ]);
  }, [state, analysis, sendImpression]);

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

  const cardProps = useMemo(
    () => ({
      entities: safeArray(analysis.pageEntities).map((entity) => ({
        id: entity.id,
        title: entity.label,
        summary: entity.description,
        actionUrl: toDefaultActionUrl(entity.label),
      })) as CardItem[],
      alternatives: safeArray(analysis.alternatives).map((item) => ({
        id: item.id,
        title: item.title,
        summary: item.summary,
        actionUrl: item.url,
      })) as CardItem[],
      graph: safeArray(analysis.graphRelations).map((item) => ({
        id: item.id,
        title: `${item.from} → ${item.to}`,
        summary: item.type,
        actionUrl: toDefaultActionUrl(`${item.from} ${item.type} ${item.to}`),
      })) as CardItem[],
      bridges: safeArray(analysis.bridgeSuggestions).map((item) => ({
        id: item.id,
        title: item.title,
        summary: item.reason,
        actionUrl: toDefaultActionUrl(item.title),
      })) as CardItem[],
      memory: safeArray(analysis.memoryRecall).map((item) => ({
        id: item.id,
        title: item.label,
        summary: item.snippet,
        actionUrl: toDefaultActionUrl(item.label),
      })) as CardItem[],
      links: safeArray(analysis.searchLinks).map((item) => ({
        id: item.id,
        title: item.title,
        summary: item.url,
        actionUrl: item.url,
      })) as CardItem[],
    }),
    [analysis],
  );

  const canInteract = isResultState(state);
  const canRequestPageAccess =
    state === 'blocked' && error.startsWith(PAGE_ACCESS_MISSING_PREFIX);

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
        {state === 'blocked' || state === 'error' ? <p>{error}</p> : null}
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
      {state === 'blocked' ? <p className="muted">Page blocked by policy before extraction.</p> : null}
      {canInteract && (
        <section>
          {cardProps.entities.length > 0 && (
            <CardSection
              title="Page Entities"
              items={cardProps.entities}
              onClick={(item) => void clickCard('pageEntities', item)}
              onDismiss={(id) => void dismissCard('pageEntities', id)}
              disabled={!canInteract}
            />
          )}
          {cardProps.alternatives.length > 0 && (
            <CardSection
              title="Alternatives"
              items={cardProps.alternatives}
              onClick={(item) => void clickCard('alternatives', item)}
              onDismiss={(id) => void dismissCard('alternatives', id)}
              disabled={!canInteract}
            />
          )}
          {cardProps.graph.length > 0 && (
            <CardSection
              title="Graph Relations"
              items={cardProps.graph}
              onClick={(item) => void clickCard('graphRelations', item)}
              onDismiss={(id) => void dismissCard('graphRelations', id)}
              disabled={!canInteract}
            />
          )}
          {cardProps.bridges.length > 0 && (
            <CardSection
              title="Bridge Suggestions"
              items={cardProps.bridges}
              onClick={(item) => void clickCard('bridgeSuggestions', item)}
              onDismiss={(id) => void dismissCard('bridgeSuggestions', id)}
              disabled={!canInteract}
            />
          )}
          {cardProps.memory.length > 0 && (
            <CardSection
              title="Memory Recall"
              items={cardProps.memory}
              onClick={(item) => void clickCard('memoryRecall', item)}
              onDismiss={(id) => void dismissCard('memoryRecall', id)}
              disabled={!canInteract}
            />
          )}
          {cardProps.links.length > 0 && (
            <CardSection
              title="Search Links"
              items={cardProps.links}
              onClick={(item) => void clickCard('searchLinks', item)}
              onDismiss={(id) => void dismissCard('searchLinks', id)}
              disabled={!canInteract}
            />
          )}
        </section>
      )}
      <p className={`muted ${debugVisible ? '' : 'hidden'}`} aria-hidden={!debugVisible}>
        Debug: visitor {identity.visitorId || 'uninitialized'} | session {identity.sessionId || 'uninitialized'}.
      </p>
    </div>
  );
}

import { useCallback, useEffect, useMemo, useState } from 'react';
import type { BrowserAnnotationResponse } from '../../src/shared/contracts/annotate';
import type { BrowserEventType } from '../../src/shared/contracts/events';
import {
  CardSection,
  type CardItem,
} from '../../src/sidepanel/components/CardSection';
import type { CardCategory, SidePanelState } from '../../src/sidepanel/state/panelState';
import {
  isResultState,
  mapCardClickEvent,
  mapCardImpressionEvent,
} from '../../src/sidepanel/state/panelState';
import { sendRuntimeMessageWithTimeout } from '../../src/shared/utils/runtimeMessaging';
import sampleResponse from '../../fixtures/sampleAnnotationResponse.json';

interface AnalyzeResult {
  status: 'ok' | 'blocked' | 'error';
  uiStatus?: SidePanelState;
  reason?: string;
  data?: BrowserAnnotationResponse;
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

interface PanelEventContext {
  tabSessionId: string | null;
  tabId: number | null;
  pageUrl: string | null;
  visitorId: string | null;
  sessionId: string | null;
}

const SAFE_HEAD_STATUS_RESPONSE = sampleResponse as BrowserAnnotationResponse;

const safeArray = <T,>(value: T[] | undefined): T[] => value ?? [];

const removeById = <T extends { id: string }>(items: T[], itemId: string): T[] =>
  items.filter((item) => item.id !== itemId);

const createEventId = () =>
  typeof crypto.randomUUID === 'function'
    ? crypto.randomUUID()
    : `${Date.now()}-${Math.random()}`;

export default function App() {
  const [state, setState] = useState<SidePanelState>('idle');
  const [analysis, setAnalysis] = useState<BrowserAnnotationResponse>(SAFE_HEAD_STATUS_RESPONSE);
  const [tabSessionId, setTabSessionId] = useState<string | null>(null);
  const [pageUrl, setPageUrl] = useState<string | null>(null);
  const [error, setError] = useState<string>('');
  const [debugVisible, setDebugVisible] = useState(false);
  const [identity, setIdentity] = useState({ visitorId: '', sessionId: '' });

  const eventContext = (tabId: number | null = null): PanelEventContext => ({
    tabSessionId,
    tabId,
    pageUrl,
    visitorId: identity.visitorId,
    sessionId: identity.sessionId,
  });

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
      };
      await sendRuntimeMessageWithTimeout({ type: 'TRACK_EVENT', event });
    },
    [identity, tabSessionId, pageUrl],
  );

  const analyzeCurrentPage = useCallback(async () => {
    setState('loading');
    setError('');
    try {
      const response = (await sendRuntimeMessageWithTimeout({
        type: 'ANALYZE_ACTIVE_PAGE',
      })) as AnalyzeResult;
      if (response.status === 'ok' && response.data) {
        setState(response.uiStatus ?? 'ready');
        setAnalysis(response.data);
        setTabSessionId(response.tabSessionId ?? null);
        setPageUrl(response.snapshot?.url ?? null);
        return;
      }
      if (response.status === 'blocked') {
        setState('blocked');
        setError(response.reason ?? 'Blocked');
        return;
      }
      setState('error');
      setError(response.reason ?? 'Unknown analysis error');
    } catch (error_) {
      setState('error');
      setError(error_ instanceof Error ? error_.message : 'Analysis request failed');
    }
  }, []);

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
    async (category: CardCategory, id: string) => {
      await trackEvent(mapCardClickEvent(category), { cardId: id, source: category });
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
        void trackEvent('page_dwell_10s', { seconds: 10 }, null);
      }, 10_000),
      setTimeout(() => {
        void trackEvent('page_dwell_30s', { seconds: 30 }, null);
      }, 30_000),
      setTimeout(() => {
        void trackEvent('page_dwell_60s', { seconds: 60 }, null);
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
      })) as CardItem[],
      alternatives: safeArray(analysis.alternatives).map((item) => ({
        id: item.id,
        title: item.title,
        summary: item.summary,
      })) as CardItem[],
      graph: safeArray(analysis.graphRelations).map((item) => ({
        id: item.id,
        title: `${item.from} → ${item.to}`,
        summary: item.type,
      })) as CardItem[],
      bridges: safeArray(analysis.bridgeSuggestions).map((item) => ({
        id: item.id,
        title: item.title,
        summary: item.reason,
      })) as CardItem[],
      memory: safeArray(analysis.memoryRecall).map((item) => ({
        id: item.id,
        title: item.label,
        summary: item.snippet,
      })) as CardItem[],
      links: safeArray(analysis.searchLinks).map((item) => ({
        id: item.id,
        title: item.title,
        summary: item.url,
      })) as CardItem[],
    }),
    [analysis],
  );

  const canInteract = isResultState(state);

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
      <section>
        {cardProps.entities.length > 0 && (
          <CardSection
            title="Page Entities"
            items={cardProps.entities}
            onClick={(id) => void clickCard('pageEntities', id)}
            onDismiss={(id) => void dismissCard('pageEntities', id)}
            disabled={!canInteract}
          />
        )}
        {cardProps.alternatives.length > 0 && (
          <CardSection
            title="Alternatives"
            items={cardProps.alternatives}
            onClick={(id) => void clickCard('alternatives', id)}
            onDismiss={(id) => void dismissCard('alternatives', id)}
            disabled={!canInteract}
          />
        )}
        {cardProps.graph.length > 0 && (
          <CardSection
            title="Graph Relations"
            items={cardProps.graph}
            onClick={(id) => void clickCard('graphRelations', id)}
            onDismiss={(id) => void dismissCard('graphRelations', id)}
            disabled={!canInteract}
          />
        )}
        {cardProps.bridges.length > 0 && (
          <CardSection
            title="Bridge Suggestions"
            items={cardProps.bridges}
            onClick={(id) => void clickCard('bridgeSuggestions', id)}
            onDismiss={(id) => void dismissCard('bridgeSuggestions', id)}
            disabled={!canInteract}
          />
        )}
        {cardProps.memory.length > 0 && (
          <CardSection
            title="Memory Recall"
            items={cardProps.memory}
            onClick={(id) => void clickCard('memoryRecall', id)}
            onDismiss={(id) => void dismissCard('memoryRecall', id)}
            disabled={!canInteract}
          />
        )}
        {cardProps.links.length > 0 && (
          <CardSection
            title="Search Links"
            items={cardProps.links}
            onClick={(id) => void clickCard('searchLinks', id)}
            onDismiss={(id) => void dismissCard('searchLinks', id)}
            disabled={!canInteract}
          />
        )}
      </section>
      <p className={`muted ${debugVisible ? '' : 'hidden'}`} aria-hidden={!debugVisible}>
        Debug: visitor {identity.visitorId || 'uninitialized'} | session {identity.sessionId || 'uninitialized'}.
      </p>
    </div>
  );
}

import type { BrowserAnnotationResponse } from '../shared/contracts/annotate';
import type { ExtractionDefaults } from '../shared/contracts/config';
import type { BrowserEventEnvelope, BrowserEventType, BrowserHeadStatus } from '../shared/contracts/events';
import {
  CLICK_EVENT_TYPES,
  DWELL_EVENT_TYPES,
  IMPRESSION_EVENT_TYPES,
} from '../shared/contracts/events';
import type { BackendClient } from './backendClient';
import type { EventQueue } from './eventQueue';
import type { ConfigClient } from './configClient';
import type { SessionIdentity } from './sessionIdentity';
import {
  extractPageSnapshot,
  type ExtractPageSnapshotResult,
  type ExtractionCaps,
} from '../content/extractPageSnapshot';
import { evaluatePagePolicy } from '../content/pageAccessPolicy';

interface AnalyzeFlowResultSuccess {
  status: 'ok';
  uiStatus: 'ready' | 'partial' | 'empty';
  data: BrowserAnnotationResponse;
  tabId: number;
  tabSessionId: string;
  snapshot: {
    url: string;
    canonicalUrl: string;
    domain: string;
    title: string;
    extractionMeta: ExtractPageSnapshotResult['extractionMeta'];
    contentHash: string;
  };
}

interface AnalyzeFlowResultError {
  status: 'error';
  reason: string;
}

interface AnalyzeFlowResultBlocked {
  status: 'blocked';
  reason: string;
}

export type AnalyzeFlowResult = AnalyzeFlowResultSuccess | AnalyzeFlowResultError | AnalyzeFlowResultBlocked;

const PAGE_ACCESS_MISSING_REASON =
  'pageAccessMissing: Chrome did not expose the active tab URL. Grant site access and retry.';

const mapHeadStatus = (status: BrowserHeadStatus | 'error'): 'ready' | 'partial' | 'empty' => {
  if (status === 'empty') {
    return 'empty';
  }
  if (status === 'partial') {
    return 'partial';
  }
  return 'ready';
};

const toCaps = (defaults: ExtractionDefaults): ExtractionCaps => ({
  visibleTextMaxChars: defaults.visibleTextMaxChars,
  selectedTextMaxChars: defaults.selectedTextMaxChars,
  headingsMaxCount: defaults.headingsMaxCount,
  linksMaxCount: defaults.linksMaxCount,
});

const randomEventId = () => {
  if (typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  return `${Date.now()}-${Math.random()}`;
};

const createAnalysisEvent = (config: {
  visitorId: string;
  sessionId: string;
  tabSessionId: string;
  tabId: number;
  canonicalUrl: string;
  pageUrl: string;
  headStatus: BrowserHeadStatus | 'error';
  contentHash: string;
}): BrowserEventEnvelope => {
  return {
    eventId: randomEventId(),
    type: 'page_analyzed',
    occurredAt: new Date().toISOString(),
    visitorId: config.visitorId,
    sessionId: config.sessionId,
    tabSessionId: config.tabSessionId,
    tabId: config.tabId,
    pageUrl: config.pageUrl,
    requestId: null,
    payload: {
      analyzedUrl: config.pageUrl,
      canonicalUrl: config.canonicalUrl,
      headStatus: config.headStatus,
      extractedTextHash: config.contentHash,
    },
  };
};

const isDwellEvent = (type: BrowserEventType): boolean => DWELL_EVENT_TYPES.has(type);
const isImpressionEvent = (type: BrowserEventType): boolean => IMPRESSION_EVENT_TYPES.has(type);
const isImmediateEvent = (type: BrowserEventType): boolean => CLICK_EVENT_TYPES.has(type);

export const createTabAnalysisCoordinator = (params: {
  backendClient: BackendClient;
  configClient: ConfigClient;
  sessionManager: SessionIdentity;
  eventQueue: EventQueue;
}) => {
  const trackEvent = async (event: BrowserEventEnvelope) => {
    if (isDwellEvent(event.type)) {
      await params.eventQueue.enqueueDwell(event);
      return;
    }
    if (isImpressionEvent(event.type)) {
      await params.eventQueue.enqueueImpression(event);
      return;
    }
    if (isImmediateEvent(event.type)) {
      await params.eventQueue.enqueueImmediate(event);
      return;
    }
    await params.eventQueue.enqueueImmediate(event);
  };

  const normalizeIncomingEvent = async (
    tabId: number,
    event: Partial<BrowserEventEnvelope> & { type: BrowserEventType },
  ): Promise<BrowserEventEnvelope> => {
    const identity = await params.sessionManager.getSessionIdentity();
    const currentTabSession = await params.sessionManager.getActiveTabSession();
    return {
      eventId: event.eventId ?? randomEventId(),
      type: event.type,
      occurredAt: event.occurredAt ?? new Date().toISOString(),
      visitorId: event.visitorId ?? identity.visitorId,
      sessionId: event.sessionId ?? identity.sessionId,
      tabSessionId: event.tabSessionId ?? currentTabSession?.tabSessionId ?? null,
      tabId: event.tabId ?? tabId,
      pageUrl: event.pageUrl ?? null,
      requestId: event.requestId ?? null,
      payload: event.payload ?? {},
    };
  };

  return {
    analyze: async (tabId: number): Promise<AnalyzeFlowResult> => {
      try {
        const tab = await chrome.tabs.get(tabId);
        const tabUrl = tab.url?.trim() ?? '';
        if (!tabUrl) {
          return {
            status: 'blocked',
            reason: PAGE_ACCESS_MISSING_REASON,
          };
        }
        const config = await params.configClient.getConfig();
        const accessDecision = evaluatePagePolicy(tabUrl, config.userExcludedDomains);

        if (!accessDecision.allowed) {
          return {
            status: 'blocked',
            reason: `${accessDecision.reason ?? 'blocked'}: ${accessDecision.details ?? 'policy blocked page'}`,
          };
        }

        const defaults = config.extractionDefaults;
        const extractionResult = await chrome.scripting.executeScript({
          target: { tabId },
          func: extractPageSnapshot,
          args: [toCaps(defaults)],
        });
        const raw = extractionResult[0]?.result as
          | (ExtractPageSnapshotResult & { hasPasswordInputs?: boolean })
          | null
          | undefined;

        if (!raw) {
          return { status: 'error', reason: 'No snapshot returned from page.' };
        }
        if (raw.hasPasswordInputs) {
          return {
            status: 'blocked',
            reason: 'passwordFieldPresent: possible credentials page',
          };
        }

        const tabSessionId = await params.sessionManager.startTabSession(tabId, raw.url);
        const identity = await params.sessionManager.getSessionIdentity();
        const annotation = await params.backendClient.annotatePage(raw, {
          visitorId: identity.visitorId,
          sessionId: identity.sessionId,
          tabSessionId,
        });

        await trackEvent(
          createAnalysisEvent({
            visitorId: identity.visitorId,
            sessionId: identity.sessionId,
            tabSessionId,
            tabId,
            canonicalUrl: raw.canonicalUrl,
            pageUrl: raw.url,
            headStatus: annotation.headStatus,
            contentHash: raw.contentHash,
          }),
        );

        return {
          status: 'ok',
          uiStatus: mapHeadStatus(annotation.headStatus),
          data: annotation,
          tabId,
          tabSessionId,
          snapshot: {
            url: raw.url,
            canonicalUrl: raw.canonicalUrl,
            domain: raw.domain,
            title: raw.title,
            extractionMeta: raw.extractionMeta,
            contentHash: raw.contentHash,
          },
        };
      } catch (error) {
        return { status: 'error', reason: error instanceof Error ? error.message : 'Unknown error' };
      }
    },

    emitEvent: async (
      event: Partial<BrowserEventEnvelope> & { type: BrowserEventType },
      tabId: number,
    ) => {
      const normalized = await normalizeIncomingEvent(tabId, event);
      await trackEvent(normalized);
    },
  };
};

import type { BrowserAnnotationResponse } from '../shared/contracts/annotate';
import type {
  BrowserConfig,
  ExtractionDefaults,
  GroupingConfig,
} from '../shared/contracts/config';
import type { BrowserEventEnvelope, BrowserEventType, BrowserHeadStatus } from '../shared/contracts/events';
import {
  DWELL_EVENT_TYPES,
  IMMEDIATE_EVENT_TYPES,
  IMPRESSION_EVENT_TYPES,
} from '../shared/contracts/events';
import type { BackendClient } from './backendClient';
import type { EventQueue } from './eventQueue';
import type { ConfigClient } from './configClient';
import type { SessionIdentity } from './sessionIdentity';
import {
  type ExtractPageSnapshotResult,
  type ExtractionCaps,
} from '../content/extractPageSnapshot';
import {
  DEFAULT_READABILITY_PROBE_RESULT,
  type ReadabilityProbeResult,
} from '../content/readabilityProbe';
import { evaluatePagePolicy } from '../content/pageAccessPolicy';
import {
  classifyPageShape,
  type PageShape,
} from '../content/pageShape';
import type { ContentScriptResponse } from '../shared/contracts/internalMessaging';
import type { BlockedReason } from '../sidepanel/state/panelState';
import { applySanityFilter } from '../sidepanel/state/sanityFilter';

interface AnalyzeFlowResultSuccess {
  status: 'ok';
  uiStatus: 'ready' | 'partial' | 'empty';
  data: BrowserAnnotationResponse;
  tabId: number;
  tabSessionId: string;
  config: {
    features: Pick<BrowserConfig['features'], 'groupedTab'>;
    grouping: GroupingConfig;
  };
  snapshot: {
    url: string;
    canonicalUrl: string;
    domain: string;
    title: string;
    extractionMeta: ExtractPageSnapshotResult['extractionMeta'];
    contentHash: string;
    readabilityProbe: ReadabilityProbeResult;
    pageShape: PageShape | null;
  };
}

interface AnalyzeFlowResultError {
  status: 'error';
  reason: string;
}

interface AnalyzeFlowResultBlocked {
  status: 'blocked';
  reason: string;
  blockedReason: BlockedReason;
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
  shape?: string;
  blockedReason?: string;
  signals?: Record<string, unknown>;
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
      ...(config.shape ? { shape: config.shape } : {}),
      ...(config.blockedReason ? { blockedReason: config.blockedReason } : {}),
      ...(config.signals ? { signals: config.signals } : {}),
    },
  };
};

const createPageShapeEvaluatedEvent = (config: {
  visitorId: string;
  sessionId: string;
  tabSessionId: string;
  tabId: number;
  pageUrl: string;
  shape: PageShape;
  signals: Record<string, unknown>;
  blocked: boolean;
  blockedReason?: string;
}): BrowserEventEnvelope => ({
  eventId: randomEventId(),
  type: 'page_shape_evaluated',
  occurredAt: new Date().toISOString(),
  visitorId: config.visitorId,
  sessionId: config.sessionId,
  tabSessionId: config.tabSessionId,
  tabId: config.tabId,
  pageUrl: config.pageUrl,
  requestId: null,
  payload: {
    shape: config.shape,
    score: config.shape === 'article_like' ? 1 : config.shape === 'list_like_coherent' ? 0.5 : 0,
    signals: config.signals,
    blocked: config.blocked,
    ...(config.blockedReason ? { blockedReason: config.blockedReason } : {}),
  },
});

const createWeakResultSuppressedEvent = (config: {
  visitorId: string;
  sessionId: string;
  tabSessionId: string;
  tabId: number;
  pageUrl: string;
  requestId: string | null;
  topEntityScore: number;
  resultDiversity: number;
  shape: PageShape | null;
}): BrowserEventEnvelope => ({
  eventId: randomEventId(),
  type: 'weak_result_suppressed',
  occurredAt: new Date().toISOString(),
  visitorId: config.visitorId,
  sessionId: config.sessionId,
  tabSessionId: config.tabSessionId,
  tabId: config.tabId,
  pageUrl: config.pageUrl,
  requestId: config.requestId,
  payload: {
    topEntityScore: config.topEntityScore,
    resultDiversity: config.resultDiversity,
    shape: config.shape,
  },
});

const isDwellEvent = (type: BrowserEventType): boolean => DWELL_EVENT_TYPES.has(type);
const isImpressionEvent = (type: BrowserEventType): boolean => IMPRESSION_EVENT_TYPES.has(type);
const isImmediateEvent = (type: BrowserEventType): boolean => IMMEDIATE_EVENT_TYPES.has(type);

export const createTabAnalysisCoordinator = (params: {
  backendClient: BackendClient;
  configClient: ConfigClient;
  sessionManager: SessionIdentity;
  eventQueue: EventQueue;
}) => {
  const readFromContentScript = async (
    tabId: number,
    caps: ExtractionCaps,
  ): Promise<ContentScriptResponse | null> => {
    try {
      return (await chrome.tabs.sendMessage(tabId, {
        type: 'EXTRACT_PAGE_CONTEXT',
        caps,
      })) as ContentScriptResponse;
    } catch {
      return null;
    }
  };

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
            blockedReason: 'policy',
          };
        }
        const config = await params.configClient.getConfig();
        const accessDecision = evaluatePagePolicy(tabUrl, config.userExcludedDomains);

        if (!accessDecision.allowed) {
          return {
            status: 'blocked',
            reason: `${accessDecision.reason ?? 'blocked'}: ${accessDecision.details ?? 'policy blocked page'}`,
            blockedReason: 'policy',
          };
        }

        const defaults = config.extractionDefaults;
        const contentResult = await readFromContentScript(tabId, toCaps(defaults));
        const raw = contentResult?.snapshot as
          | (ExtractPageSnapshotResult & { hasPasswordInputs?: boolean })
          | null
          | undefined;
        const readabilityProbe = contentResult?.readabilityProbe ?? DEFAULT_READABILITY_PROBE_RESULT;

        if (!raw) {
          return { status: 'error', reason: 'No snapshot returned from page.' };
        }
        if (raw.hasPasswordInputs) {
          return {
            status: 'blocked',
            reason: 'passwordFieldPresent: possible credentials page',
            blockedReason: 'sensitive_page',
          };
        }

        const tabSessionId = await params.sessionManager.startTabSession(tabId, raw.url);
        const identity = await params.sessionManager.getSessionIdentity();
        const pageShape = config.features.pageShapeGuard
          ? classifyPageShape(
              {
                snapshot: raw,
                readabilityProbe,
              },
              config.pageShape,
            )
          : null;

        if (pageShape) {
          const blockedByShape = pageShape.shape === 'multi_topic_index';
          await trackEvent(
            createPageShapeEvaluatedEvent({
              visitorId: identity.visitorId,
              sessionId: identity.sessionId,
              tabSessionId,
              tabId,
              pageUrl: raw.url,
              shape: pageShape.shape,
              signals: pageShape.signals as unknown as Record<string, unknown>,
              blocked: blockedByShape,
              blockedReason: blockedByShape ? 'page_shape_index' : undefined,
            }),
          );

          if (blockedByShape) {
            await trackEvent(
              createAnalysisEvent({
                visitorId: identity.visitorId,
                sessionId: identity.sessionId,
                tabSessionId,
                tabId,
                canonicalUrl: raw.canonicalUrl,
                pageUrl: raw.url,
                headStatus: 'blocked',
                contentHash: raw.contentHash,
                shape: pageShape.shape,
                blockedReason: 'page_shape_index',
                signals: pageShape.signals as unknown as Record<string, unknown>,
              }),
            );

            return {
              status: 'blocked',
              reason: 'This page looks like a link index rather than a single technical article.',
              blockedReason: 'page_shape_index',
            };
          }
        }

        const annotation = await params.backendClient.annotatePage(raw, {
          visitorId: identity.visitorId,
          sessionId: identity.sessionId,
          tabSessionId,
        });
        const sanityDecision = applySanityFilter(annotation, config.sanityFilter, {
          enabled: config.features.sanityFilter,
          shape: pageShape?.shape ?? null,
        });

        if (sanityDecision.suppressed) {
          await trackEvent(
            createWeakResultSuppressedEvent({
              visitorId: identity.visitorId,
              sessionId: identity.sessionId,
              tabSessionId,
              tabId,
              pageUrl: raw.url,
              requestId: annotation.metadata?.requestId ?? null,
              topEntityScore: sanityDecision.topEntityScore,
              resultDiversity: sanityDecision.resultDiversity,
              shape: pageShape?.shape ?? null,
            }),
          );
          await trackEvent(
            createAnalysisEvent({
              visitorId: identity.visitorId,
              sessionId: identity.sessionId,
              tabSessionId,
              tabId,
              canonicalUrl: raw.canonicalUrl,
              pageUrl: raw.url,
              headStatus: 'blocked',
              contentHash: raw.contentHash,
            }),
          );

          return {
            status: 'blocked',
            reason: 'Results for this page are too weak to present confidently.',
            blockedReason: 'weak_results',
          };
        }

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
          config: {
            features: {
              groupedTab: config.features.groupedTab,
            },
            grouping: config.grouping,
          },
          snapshot: {
            url: raw.url,
            canonicalUrl: raw.canonicalUrl,
            domain: raw.domain,
            title: raw.title,
            extractionMeta: raw.extractionMeta,
            contentHash: raw.contentHash,
            readabilityProbe,
            pageShape: pageShape?.shape ?? null,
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

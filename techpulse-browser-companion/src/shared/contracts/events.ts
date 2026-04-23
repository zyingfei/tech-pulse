export type BrowserEventType =
  | 'page_analyzed'
  | 'page_shape_evaluated'
  | 'grouped_tab_viewed'
  | 'overview_tab_viewed'
  | 'weak_result_suppressed'
  | 'entity_impression'
  | 'entity_click'
  | 'alternative_impression'
  | 'alternative_click'
  | 'graph_relation_impression'
  | 'graph_relation_click'
  | 'bridge_suggestion_impression'
  | 'bridge_suggestion_click'
  | 'memory_recall_impression'
  | 'memory_recall_click'
  | 'search_link_click'
  | 'dismiss_card'
  | 'page_dwell_10s'
  | 'page_dwell_30s'
  | 'page_dwell_60s';

export interface BrowserEventEnvelopeBase {
  eventId: string;
  type: BrowserEventType;
  occurredAt: string;
  visitorId: string;
  sessionId: string;
  tabSessionId: string | null;
  tabId: number | null;
  pageUrl: string | null;
  payload: Record<string, unknown>;
  requestId: string | null;
}

export interface PageAnalyzedPayload {
  analyzedUrl: string;
  canonicalUrl: string | null;
  headStatus: BrowserHeadStatus;
  extractedTextHash: string;
}

export interface PageShapeEvaluatedPayload {
  shape: string;
  score: number;
  signals: Record<string, unknown>;
  blocked: boolean;
  blockedReason?: string;
}

export interface DwellEventPayload {
  seconds: 10 | 30 | 60;
}

export interface CardPayload {
  cardId: string;
  source: string;
  tab?: 'grouped' | 'overview';
}

export interface WeakResultSuppressedPayload {
  topEntityScore: number;
  resultDiversity: number;
  shape: string | null;
  reason?: string;
}

export type BrowserEventPayloads = {
  page_analyzed: PageAnalyzedPayload;
  page_shape_evaluated: PageShapeEvaluatedPayload;
  grouped_tab_viewed: Record<string, never>;
  overview_tab_viewed: Record<string, never>;
  weak_result_suppressed: WeakResultSuppressedPayload;
  entity_impression: CardPayload;
  entity_click: CardPayload;
  alternative_impression: CardPayload;
  alternative_click: CardPayload;
  graph_relation_impression: CardPayload;
  graph_relation_click: CardPayload;
  bridge_suggestion_impression: CardPayload;
  bridge_suggestion_click: CardPayload;
  memory_recall_impression: CardPayload;
  memory_recall_click: CardPayload;
  search_link_click: CardPayload;
  dismiss_card: CardPayload;
  page_dwell_10s: DwellEventPayload;
  page_dwell_30s: DwellEventPayload;
  page_dwell_60s: DwellEventPayload;
};

export type BrowserEventEnvelope = BrowserEventEnvelopeBase & {
  payload: Partial<BrowserEventPayloads[keyof BrowserEventPayloads]>;
};

export interface BrowserRejectedEvent {
  eventId: string;
  reason: string;
}

export interface BrowserEventsBatchResponse {
  accepted: number;
  rejected: BrowserRejectedEvent[];
}

export const EVENT_TYPE_KEYS: Record<BrowserEventType, boolean> = {
  page_analyzed: true,
  page_shape_evaluated: true,
  grouped_tab_viewed: true,
  overview_tab_viewed: true,
  weak_result_suppressed: true,
  entity_impression: true,
  entity_click: true,
  alternative_impression: true,
  alternative_click: true,
  graph_relation_impression: true,
  graph_relation_click: true,
  bridge_suggestion_impression: true,
  bridge_suggestion_click: true,
  memory_recall_impression: true,
  memory_recall_click: true,
  search_link_click: true,
  dismiss_card: true,
  page_dwell_10s: true,
  page_dwell_30s: true,
  page_dwell_60s: true,
};

export const CLICK_EVENT_TYPES = new Set<BrowserEventType>([
  'entity_click',
  'alternative_click',
  'graph_relation_click',
  'bridge_suggestion_click',
  'memory_recall_click',
  'search_link_click',
  'dismiss_card',
  'page_analyzed',
  'grouped_tab_viewed',
  'overview_tab_viewed',
  'page_shape_evaluated',
  'weak_result_suppressed',
]);

export const IMPRESSION_EVENT_TYPES = new Set<BrowserEventType>([
  'entity_impression',
  'alternative_impression',
  'graph_relation_impression',
  'bridge_suggestion_impression',
  'memory_recall_impression',
]);

export const IMMEDIATE_EVENT_TYPES = new Set<BrowserEventType>([
  'page_analyzed',
  'page_shape_evaluated',
  'grouped_tab_viewed',
  'overview_tab_viewed',
  'weak_result_suppressed',
  'dismiss_card',
  ...CLICK_EVENT_TYPES,
]);

export const DWELL_EVENT_TYPES = new Set<BrowserEventType>([
  'page_dwell_10s',
  'page_dwell_30s',
  'page_dwell_60s',
]);

export const CAUSAL_EVENT_TYPES: ReadonlySet<BrowserEventType> = new Set([
  'entity_impression',
  'entity_click',
  'alternative_impression',
  'alternative_click',
  'graph_relation_impression',
  'graph_relation_click',
  'bridge_suggestion_impression',
  'bridge_suggestion_click',
  'memory_recall_impression',
  'memory_recall_click',
  'search_link_click',
  'dismiss_card',
  'weak_result_suppressed',
  'page_dwell_10s',
  'page_dwell_30s',
  'page_dwell_60s',
]);

export type BrowserEventWithType<T extends BrowserEventType> = BrowserEventEnvelopeBase & {
  type: T;
  payload: BrowserEventPayloads[T];
};

export const isBrowserEventType = (value: string): value is BrowserEventType =>
  value in EVENT_TYPE_KEYS;

export type BrowserHeadStatus = 'complete' | 'partial' | 'empty' | 'blocked';

import type { BrowserEventType } from '../../shared/contracts/events';
import { CAUSAL_EVENT_TYPES } from '../../shared/contracts/events';

export type SidePanelState = 'idle' | 'loading' | 'blocked' | 'partial' | 'ready' | 'empty' | 'error';

export type BlockedReason = 'policy' | 'sensitive_page' | 'page_shape_index' | 'weak_results';

export type PanelTab = 'grouped' | 'overview';

export type CardCategory =
  | 'pageEntities'
  | 'alternatives'
  | 'graphRelations'
  | 'bridgeSuggestions'
  | 'memoryRecall'
  | 'searchLinks';

export interface PanelEventContext {
  tabSessionId: string | null;
  tabId: number | null;
  pageUrl: string | null;
  visitorId: string | null;
  sessionId: string | null;
  requestId: string | null;
}

export const mapCardClickEvent = (category: CardCategory): BrowserEventType => {
  if (category === 'pageEntities') {
    return 'entity_click';
  }
  if (category === 'alternatives') {
    return 'alternative_click';
  }
  if (category === 'graphRelations') {
    return 'graph_relation_click';
  }
  if (category === 'bridgeSuggestions') {
    return 'bridge_suggestion_click';
  }
  if (category === 'memoryRecall') {
    return 'memory_recall_click';
  }
  return 'search_link_click';
};

export const mapCardImpressionEvent = (category: CardCategory): BrowserEventType | null => {
  if (category === 'pageEntities') {
    return 'entity_impression';
  }
  if (category === 'alternatives') {
    return 'alternative_impression';
  }
  if (category === 'graphRelations') {
    return 'graph_relation_impression';
  }
  if (category === 'bridgeSuggestions') {
    return 'bridge_suggestion_impression';
  }
  if (category === 'memoryRecall') {
    return 'memory_recall_impression';
  }
  return null;
};

export const mapEventRequestId = (
  type: BrowserEventType,
  context: Pick<PanelEventContext, 'requestId'>,
): string | null => (CAUSAL_EVENT_TYPES.has(type) ? context.requestId : null);

export const isResultState = (state: SidePanelState): boolean =>
  state === 'ready' || state === 'partial' || state === 'empty';

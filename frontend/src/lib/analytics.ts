import { ensureVisitorId, touchSessionId } from './cookies';
import { analyticsQueue } from './analyticsQueue';

export type AnalyticsEvent =
  | {
      type: 'search';
      query: string;
      resultCount: number;
      source: 'live' | 'mock';
    }
  | {
      type: 'click';
      query: string;
      entityId: string;
      entityName: string;
      position: number;
      source: 'live' | 'mock';
    }
  | {
      type: 'view';
      entityId: string;
      entityName: string;
      query: string;
      source: 'live' | 'mock';
    };

function buildPayload(event: AnalyticsEvent): Record<string, unknown> {
  if (event.type === 'search') return { resultCount: event.resultCount };
  if (event.type === 'click' || event.type === 'view') return { entityName: event.entityName };
  return {};
}

export function trackAnalytics(event: AnalyticsEvent): void {
  const visitorId = ensureVisitorId();
  const sessionId = touchSessionId();
  const timestamp = new Date().toISOString();

  console.info('[tp analytics]', { ...event, visitorId, sessionId, timestamp });

  analyticsQueue.enqueue({
    input: {
      visitorId,
      sessionId,
      eventType: event.type,
      entityId: 'entityId' in event ? event.entityId : '',
      query: 'query' in event ? event.query : '',
      position: 'position' in event ? event.position : 0,
      occurredAt: timestamp,
      source: event.source,
      payloadJson: JSON.stringify(buildPayload(event)),
    },
  });
}
